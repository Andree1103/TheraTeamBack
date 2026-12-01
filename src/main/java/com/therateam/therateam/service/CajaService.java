package com.therateam.therateam.service;

import com.therateam.therateam.dto.CajaResumenDTO;
import com.therateam.therateam.dto.CajaResumenMesDTO;
import com.therateam.therateam.dto.CerrarCajaRequest;
import com.therateam.therateam.model.CierreCaja;
import com.therateam.therateam.model.Configuracion;
import com.therateam.therateam.repository.CierreCajaRepository;
import com.therateam.therateam.repository.ConfiguracionRepository;
import com.therateam.therateam.repository.PagoRepository;
import com.therateam.therateam.repository.UsuarioRepository;
import com.therateam.therateam.repository.VentaItemRepository;
import com.therateam.therateam.dto.VentaResumenDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Cierre de caja por turno: cada día se puede cerrar hasta dos veces — turno 1 (desde el inicio
 * del día hasta la hora de corte configurada) y turno 2 (desde la hora de corte hasta el fin del
 * día). Ingresos del turno (agrupados por método de pago, calculados en vivo desde Pago) +
 * egresos manuales del turno = saldo final, que se arrastra como saldo inicial del turno
 * siguiente (turno 2 del mismo día, o turno 1 del día siguiente). Equivalente a la hoja
 * CUADRARCAJA del sistema anterior en Excel, ahora con dos cortes diarios.
 */
@Service
@RequiredArgsConstructor
public class CajaService {

    private static final String CLAVE_HORA_CORTE = "CAJA_HORA_CORTE_TURNO1";
    private static final LocalTime CORTE_POR_DEFECTO = LocalTime.of(13, 0);

    private final CierreCajaRepository cierreCajaRepository;
    private final PagoRepository pagoRepository;
    private final ConfiguracionRepository configuracionRepository;
    private final VentaItemRepository ventaItemRepository;
    private final UsuarioRepository usuarioRepository;

    /** Hora de corte entre el turno 1 y el turno 2 — editable desde Configuraciones (clave CAJA_HORA_CORTE_TURNO1). */
    public LocalTime horaCorte() {
        return configuracionRepository.findBySedeIsNullAndClave(CLAVE_HORA_CORTE)
                .map(c -> {
                    try { return LocalTime.parse(c.getValor(), DateTimeFormatter.ofPattern("HH:mm")); }
                    catch (Exception e) { return CORTE_POR_DEFECTO; }
                })
                .orElse(CORTE_POR_DEFECTO);
    }

    @Transactional
    public String actualizarHoraCorte(String horaHHmm) {
        LocalTime.parse(horaHHmm, DateTimeFormatter.ofPattern("HH:mm"));
        Configuracion conf = configuracionRepository.findBySedeIsNullAndClave(CLAVE_HORA_CORTE)
                .orElseGet(Configuracion::new);
        conf.setClave(CLAVE_HORA_CORTE);
        conf.setValor(horaHHmm);
        conf.setDescripcion("Hora de corte entre el turno 1 y turno 2 de caja (formato HH:mm)");
        configuracionRepository.save(conf);
        return horaHHmm;
    }

    /**
     * Los dos turnos de cada dia del rango, para exportar varios dias de una vez.
     *
     * Reaprovecha resumenDia en lugar de montar una consulta nueva: el reparto por concepto,
     * por metodo y por producto ya esta resuelto y probado ahi, y duplicarlo en SQL para el
     * export seria la manera de que un dia las dos vistas dejaran de coincidir.
     *
     * El tope de 92 dias no es por rendimiento —son dos consultas ligeras por dia— sino para
     * que un rango tecleado mal (2020 a 2026) no se lleve por delante el servidor.
     */
    @Transactional(readOnly = true)
    public List<CajaResumenDTO> resumenRango(LocalDate desde, LocalDate hasta) {
        if (desde == null || hasta == null) {
            throw new IllegalArgumentException("Indica la fecha de inicio y la de fin.");
        }
        if (hasta.isBefore(desde)) {
            throw new IllegalArgumentException("La fecha de fin no puede ser anterior a la de inicio.");
        }
        if (desde.plusDays(92).isBefore(hasta)) {
            throw new IllegalArgumentException("El rango no puede pasar de 92 dias.");
        }
        List<CajaResumenDTO> resultado = new java.util.ArrayList<>();
        for (LocalDate d = desde; !d.isAfter(hasta); d = d.plusDays(1)) {
            for (int turno : new int[] { 1, 2 }) {
                CajaResumenDTO r = resumenDia(d, turno);
                // Los turnos sin un solo ingreso no se mandan: en un rango de un mes serian la
                // mitad de las filas, todas a cero, y el Excel se lee peor.
                boolean vacio = (r.getIngresosPorMetodo() == null || r.getIngresosPorMetodo().isEmpty())
                             && (r.getIngresosFueraDeCaja() == null || r.getIngresosFueraDeCaja().isEmpty());
                if (!vacio) resultado.add(r);
            }
        }
        return resultado;
    }

    @Transactional(readOnly = true)
    public CajaResumenDTO resumenDia(LocalDate fecha, Integer turnoParam) {
        int turno = (turnoParam != null && turnoParam == 2) ? 2 : 1;
        LocalTime corte = horaCorte();
        LocalDateTime inicioRango = turno == 1 ? fecha.atStartOfDay() : fecha.atTime(corte);
        LocalDateTime finRango = turno == 1 ? fecha.atTime(corte) : fecha.plusDays(1).atStartOfDay();

        Ingresos ingresos = ingresosEntre(inicioRango, finRango);
        List<CajaResumenDTO.IngresoMetodo> ingresosPorMetodo = ingresos.porMetodo();
        BigDecimal totalIngresos = ingresos.total();

        List<CajaResumenDTO.IngresoMetodo> fueraDeCaja = ingresos.fueraDeCaja();
        BigDecimal totalFueraDeCaja = ingresos.totalFueraDeCaja();
        List<CajaResumenDTO.IngresoConcepto> ingresosPorConcepto = ingresos.porConcepto();

        // Qué se vendió en el turno: el detalle detrás de la fila "Productos".
        List<VentaResumenDTO> ventasPorProducto = ventaItemRepository.resumenPorProducto(inicioRango, finRango);

        // Y el detalle de la otra fila del mismo bloque: los cobros aparte que no son producto.
        List<com.therateam.therateam.dto.CobroAdicionalDTO> cobrosAdicionales =
                pagoRepository.cobrosAdicionalesEntreFechas(inicioRango, finRango);

        // Lo que salio del cajon por devoluciones. Se calcula en vivo, igual que los ingresos.
        BigDecimal devoluciones = pagoRepository.sumDevolucionesEntreFechas(inicioRango, finRango);
        if (devoluciones == null) devoluciones = BigDecimal.ZERO;
        List<com.therateam.therateam.dto.CobroAdicionalDTO> detalleDevoluciones =
                pagoRepository.devolucionesEntreFechas(inicioRango, finRango);

        BigDecimal saldoInicial = cierreCajaRepository.findAnteriores(fecha, turno, PageRequest.of(0, 1))
                .stream().findFirst().map(CierreCaja::getSaldoFinal).orElse(BigDecimal.ZERO);

        var cierreExistente = cierreCajaRepository.findByFechaAndTurno(fecha, turno);
        BigDecimal egresos = cierreExistente.map(CierreCaja::getEgresos).orElse(BigDecimal.ZERO);
        String comentario = cierreExistente.map(CierreCaja::getComentario).orElse(null);
        boolean cerrado = cierreExistente.isPresent();
        String cerradoPorNombre = cierreExistente
                .map(c -> c.getCerradoPor() != null ? c.getCerradoPor().getNombre() + " " + c.getCerradoPor().getApellido() : null)
                .orElse(null);

        BigDecimal saldoFinal = saldoInicial.add(totalIngresos).subtract(egresos).subtract(devoluciones);

        return new CajaResumenDTO(fecha, turno, corte.format(DateTimeFormatter.ofPattern("HH:mm")),
                saldoInicial, ingresosPorMetodo, ingresosPorConcepto, ventasPorProducto,
                cobrosAdicionales, fueraDeCaja, totalFueraDeCaja, totalIngresos,
                devoluciones, detalleDevoluciones,
                egresos, comentario, saldoFinal, cerrado, cerradoPorNombre);
    }

    /**
     * Lo que entró en un tramo de tiempo, en los dos cortes que se usan en pantalla: por método
     * de pago y por concepto, más lo cobrado con métodos que no son dinero en caja.
     *
     * Está aparte porque lo piden el turno y el mes, y son la misma pregunta hecha sobre un
     * rango distinto. Mientras salga de aquí, no puede pasar que un cambio en cómo se reparte
     * un cobro aparezca en una pantalla y en la otra no.
     */
    private Ingresos ingresosEntre(LocalDateTime inicio, LocalDateTime fin) {
        List<CajaResumenDTO.IngresoMetodo> porMetodo = pagoRepository
                .sumMontoPorMetodoEntreFechas(inicio, fin).stream()
                .map(row -> new CajaResumenDTO.IngresoMetodo(
                        (Long) row[0],
                        row[1] != null ? (String) row[1] : "Sin método",
                        (BigDecimal) row[2]))
                .collect(Collectors.toList());
        BigDecimal total = porMetodo.stream()
                .map(CajaResumenDTO.IngresoMetodo::getMonto)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // Lo cobrado con un metodo que no es dinero en caja. Va aparte y no toca el arqueo:
        // el cierre tiene que cuadrar contra lo que hay en el cajon, y de esto no hay nada.
        List<CajaResumenDTO.IngresoMetodo> fueraDeCaja = pagoRepository
                .sumFueraDeCajaEntreFechas(inicio, fin).stream()
                .map(row -> new CajaResumenDTO.IngresoMetodo(
                        (Long) row[0],
                        row[1] != null ? (String) row[1] : "Sin método",
                        (BigDecimal) row[2]))
                .collect(Collectors.toList());
        BigDecimal totalFueraDeCaja = fueraDeCaja.stream()
                .map(CajaResumenDTO.IngresoMetodo::getMonto)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // El mismo dinero, cortado por concepto en vez de por método de pago. Son excluyentes
        // entre sí y su suma da el total — dos vistas del mismo dinero, no dos totales.
        List<CajaResumenDTO.IngresoConcepto> porConcepto = new java.util.ArrayList<>();
        agregarConcepto(porConcepto, "TERAPIAS", "Terapias y paquetes",
                pagoRepository.sumTerapiasEntreFechas(inicio, fin));
        agregarConcepto(porConcepto, "PRODUCTOS", "Productos",
                pagoRepository.sumProductosEntreFechas(inicio, fin));
        agregarConcepto(porConcepto, "OTROS", "Otros cobros",
                pagoRepository.sumOtrosCobrosEntreFechas(inicio, fin));

        return new Ingresos(porMetodo, total, fueraDeCaja, totalFueraDeCaja, porConcepto);
    }

    /** Los ingresos de un rango, en los cortes que se enseñan. Interno: no sale al JSON. */
    private record Ingresos(List<CajaResumenDTO.IngresoMetodo> porMetodo,
                            BigDecimal total,
                            List<CajaResumenDTO.IngresoMetodo> fueraDeCaja,
                            BigDecimal totalFueraDeCaja,
                            List<CajaResumenDTO.IngresoConcepto> porConcepto) {}

    /**
     * Lo cobrado en un mes entero. Sin turnos, sin saldo inicial y sin arqueo.
     *
     * El turno se parte por la hora de corte porque ahí hay que contar el cajon y firmar; un mes
     * no se cuenta, se mira. Por eso esto no es la suma de los cierres sino una consulta propia
     * sobre el periodo: así un mes con turnos sin cerrar da la misma cifra que uno con todos
     * cerrados, que es lo que se espera de "cuánto se cobró en noviembre".
     */
    @Transactional(readOnly = true)
    public CajaResumenMesDTO resumenMes(Integer anioParam, Integer mesParam) {
        LocalDate hoy = LocalDate.now();
        int anio = anioParam != null ? anioParam : hoy.getYear();
        int mes = mesParam != null ? mesParam : hoy.getMonthValue();
        if (mes < 1 || mes > 12) {
            throw new IllegalArgumentException("El mes tiene que estar entre 1 y 12.");
        }
        if (anio < 2000 || anio > 2100) {
            throw new IllegalArgumentException("El año no parece válido.");
        }

        LocalDate primero = LocalDate.of(anio, mes, 1);
        LocalDate ultimo = primero.withDayOfMonth(primero.lengthOfMonth());
        // Hasta el arranque del dia siguiente, no hasta las 23:59: un cobro de las 23:59:30 del
        // ultimo dia del mes es de este mes.
        Ingresos ingresos = ingresosEntre(primero.atStartOfDay(), ultimo.plusDays(1).atStartOfDay());

        return new CajaResumenMesDTO(anio, mes, primero, ultimo,
                ingresos.porMetodo(), ingresos.porConcepto(), ingresos.total(),
                ingresos.fueraDeCaja(), ingresos.totalFueraDeCaja());
    }

    /** Solo se lista el concepto que movió plata: un cero cada día es ruido en el cierre. */
    private void agregarConcepto(List<CajaResumenDTO.IngresoConcepto> destino,
                                  String clave, String nombre, BigDecimal monto) {
        BigDecimal m = monto != null ? monto : BigDecimal.ZERO;
        if (m.compareTo(BigDecimal.ZERO) != 0) {
            destino.add(new CajaResumenDTO.IngresoConcepto(clave, nombre, m));
        }
    }

    @Transactional
    public CajaResumenDTO cerrarDia(CerrarCajaRequest req) {
        LocalDate fecha = req.getFecha();
        int turno = (req.getTurno() != null && req.getTurno() == 2) ? 2 : 1;
        CierreCaja cierre = cierreCajaRepository.findByFechaAndTurno(fecha, turno).orElseGet(CierreCaja::new);

        CajaResumenDTO resumenPrevio = resumenDia(fecha, turno);

        // Quien firma estas cifras.
        //
        // La columna existe desde siempre y nadie la llenaba: el historial y su Excel traian una
        // casilla "cerrado por" en blanco en todos los cierres. Se pone en cada cierre, tambien
        // al actualizarlo, porque lo que interesa es quien respalda el arqueo que se esta
        // mirando; el primero que lo cerro queda igual en idusuario_creacion, que no se toca.
        Long quien = com.therateam.therateam.config.SecurityUtils.currentUserId();
        if (quien != null) usuarioRepository.findById(quien).ifPresent(cierre::setCerradoPor);

        cierre.setFecha(fecha);
        cierre.setTurno(turno);
        cierre.setSaldoInicial(resumenPrevio.getSaldoInicial());
        cierre.setTotalIngresos(resumenPrevio.getTotalIngresos());
        cierre.setEgresos(req.getEgresos() != null ? req.getEgresos() : BigDecimal.ZERO);
        cierre.setComentario(req.getComentario());
        // Lo devuelto tambien salio del cajon: se resta aqui igual que en el resumen, para que
        // el saldo que queda firmado sea el mismo que la pantalla enseñaba al firmarlo.
        cierre.setSaldoFinal(resumenPrevio.getSaldoInicial()
                .add(resumenPrevio.getTotalIngresos())
                .subtract(cierre.getEgresos())
                .subtract(resumenPrevio.getDevoluciones() != null
                        ? resumenPrevio.getDevoluciones() : BigDecimal.ZERO));

        cierreCajaRepository.save(cierre);
        return resumenDia(fecha, turno);
    }

    @Transactional(readOnly = true)
    public List<CierreCaja> historial(LocalDate desde, LocalDate hasta) {
        return cierreCajaRepository.findByFechaBetweenOrderByFechaDescTurnoDesc(desde, hasta);
    }
}
