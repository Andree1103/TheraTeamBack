package com.therateam.therateam.service;

import com.therateam.therateam.dto.CitaConPacienteRequest;
import com.therateam.therateam.dto.CitaDTO;
import com.therateam.therateam.dto.CitaRapidaRequest;
import com.therateam.therateam.dto.LoteResumenDTO;
import com.therateam.therateam.dto.PacienteInput;
import com.therateam.therateam.dto.PorDevolverDTO;
import com.therateam.therateam.model.*;
import com.therateam.therateam.repository.*;
import com.therateam.therateam.config.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class CitaService {

    private final CitaRepository citaRepository;
    private final PacienteRepository pacienteRepository;
    private final PacienteService pacienteService;
    private final TerapeutaRepository terapeutaRepository;
    private final TipoTerapiaRepository tipoTerapiaRepository;
    private final TratamientoRepository tratamientoRepository;
    private final SesionRepository sesionRepository;
    private final CatEstadoTratamientoRepository catEstadoTratamientoRepository;
    private final CatEstadoSesionRepository catEstadoSesionRepository;
    private final CatEstadoCitaRepository catEstadoCitaRepository;
    private final CatModalidadRepository catModalidadRepository;
    private final CatEstadoPagoCitaRepository catEstadoPagoCitaRepository;
    private final PagoRepository pagoRepository;
    private final AtencionClinicaRepository atencionClinicaRepository;
    private final AtencionMetricaRepository atencionMetricaRepository;
    private final CatMetodoPagoRepository catMetodoPagoRepository;
    private final DisponibilidadService disponibilidadService;
    private final PagoService pagoService;
    private final LibroService libro;
    private final AsientoLineaRepository lineaRepository;
    private final SaldoMovimientoService saldoMovimientoService;
    private final com.therateam.therateam.repository.CitaHistorialRepository citaHistorialRepository;
    private final UsuarioRepository usuarioRepository;
    private final CuentaCreditoService cuentaCreditoService;
    private final RepartoPaqueteService repartoPaquete;

    /**
     * Las claves que significan "esta cita ya no va".
     *
     * Hoy la única que se escribe es ANULADA: el porqué se guarda como texto en la cita, no como
     * estados distintos. Las dos viejas se mantienen en la lista porque siguen existiendo en el
     * catálogo (desactivadas) y bastaría una fila sin migrar para que una cita anulada volviera a
     * contar como activa — bloqueando su horario y ensuciando las métricas.
     */
    private static final List<String> ESTADOS_CANCELADOS =
            List.of("ANULADA", "CANCELADA_PACIENTE", "CANCELADA_CLINICA");

    /**
     * Estados en los que la cita ya no ocupa su hueco. La lista vive en EstadosDeCita porque
     * DisponibilidadService hace la misma pregunta y las dos copias ya se habían separado: aquí
     * faltaban las inasistencias, así que un paciente que no vino seguía reservando su hora.
     */
    private static final List<String> ESTADOS_QUE_NO_OCUPAN = EstadosDeCita.NO_OCUPAN_SU_HORA;

    public List<CitaDTO> findAll() {
        return citaRepository.findAllProjected(org.springframework.data.domain.Pageable.unpaged()).getContent();
    }

    /** `terapeutaIdRestriccion` acota los resultados a un solo terapeuta (citasSoloPropias=true); null = sin restricción. */
    public Page<CitaDTO> findAllPaged(Pageable pageable, Long terapeutaIdRestriccion) {
        if (terapeutaIdRestriccion == null) return citaRepository.findAllProjected(pageable);
        return citaRepository.findByFiltrosProjected(null, null, null, terapeutaIdRestriccion, null, false, null, null,
                null, null, null, true, List.of(-1L), pageable);
    }

    public Page<CitaDTO> findByFiltrosPaged(LocalDateTime fechaInicio, LocalDateTime fechaFin, String terapeuta,
                                             Long terapeutaIdRestriccion, String estadoKey, String paciente,
                                             Long areaId, Long metodoPagoId, Pageable pageable) {
        return findByFiltrosPaged(fechaInicio, fechaFin, terapeuta, terapeutaIdRestriccion, estadoKey, paciente,
                areaId, metodoPagoId, null, null, null, pageable);
    }

    /**
     * Variante con los filtros que usa la agenda: estado de pago, tipo de terapia y varios
     * terapeutas a la vez. Antes la agenda se traía la semana entera y descartaba en el navegador
     * lo que no cumplía; con muchos usuarios eso es memoria y red gastadas en filas que nadie ve.
     */
    public Page<CitaDTO> findByFiltrosPaged(LocalDateTime fechaInicio, LocalDateTime fechaFin, String terapeuta,
                                             Long terapeutaIdRestriccion, String estadoKey, String paciente,
                                             Long areaId, Long metodoPagoId, String estadoPagoKey,
                                             String tipoTerapiaKey, List<Long> terapeutaIds, Pageable pageable) {
        return findByFiltrosPaged(fechaInicio, fechaFin, terapeuta, terapeutaIdRestriccion, estadoKey,
                paciente, areaId, metodoPagoId, estadoPagoKey, tipoTerapiaKey, terapeutaIds, false, pageable);
    }

    /** Igual, pudiendo sumar las citas que ya pasaron y nadie marco. Ver CitaRepository.sinMarca. */
    public Page<CitaDTO> findByFiltrosPaged(LocalDateTime fechaInicio, LocalDateTime fechaFin, String terapeuta,
                                             Long terapeutaIdRestriccion, String estadoKey, String paciente,
                                             Long areaId, Long metodoPagoId, String estadoPagoKey,
                                             String tipoTerapiaKey, List<Long> terapeutaIds,
                                             boolean sinMarca, Pageable pageable) {
        boolean sinFiltroTerapeutas = terapeutaIds == null || terapeutaIds.isEmpty();
        // Con la lista vacía la consulta nunca llega al IN, pero JPA igual exige un valor: se manda
        // un id imposible en vez de null para no depender de cómo cada driver trate la colección.
        List<Long> ids = sinFiltroTerapeutas ? List.of(-1L) : terapeutaIds;
        return conQuienLaToco(citaRepository.findByFiltrosProjected(fechaInicio, fechaFin,
                // terapeuta y paciente se comparan con LIKE LOWER(...): van en minúscula.
                paraLike(terapeuta), terapeutaIdRestriccion, estadoKey, sinMarca, paraLike(paciente),
                // estadoPagoKey y tipoTerapiaKey se comparan por igualdad contra la columna `key`,
                // que está en mayúscula ('PAGADA', 'KIDS'): pasarlas a minúscula no encontraría nada.
                areaId, metodoPagoId, soloBlanco(estadoPagoKey), soloBlanco(tipoTerapiaKey),
                sinFiltroTerapeutas, ids, traducirOrden(pageable)));
    }

    /**
     * Rellena quien edito la cita por ultima vez y quien registro su atencion.
     *
     * Hasta ahora el Excel de Citas y el de Atenciones solo decian quien CREO la cita, que casi
     * nunca es quien hizo lo que se esta revisando: una cita la agenda recepcion y la atencion la
     * registra el terapeuta horas despues.
     *
     * Una sola consulta para toda la pagina, no una por fila: son dos JOIN contra Usuario y el
     * listado puede traer 10.000 filas cuando se exporta.
     */
    private Page<CitaDTO> conQuienLaToco(Page<CitaDTO> pagina) {
        conQuienLaToco(pagina.getContent());
        return pagina;
    }

    /** Misma mano, sobre una lista suelta: la ficha del paciente no pagina sus citas. */
    private List<CitaDTO> conQuienLaToco(List<CitaDTO> citas) {
        List<Long> ids = citas.stream().map(CitaDTO::getId)
                .filter(java.util.Objects::nonNull).toList();
        if (ids.isEmpty()) return citas;

        java.util.Map<Long, Object[]> porCita = new java.util.HashMap<>();
        for (Object[] f : citaRepository.quienLaToco(ids)) {
            porCita.put(((Number) f[0]).longValue(), f);
        }
        citas.forEach(dto -> {
            Object[] q = porCita.get(dto.getId());
            if (q != null) {
                dto.setUsuarioModificacionNombre(q[1] != null ? q[1].toString() : null);
                dto.setUsuarioAtencionNombre(q[2] != null ? q[2].toString() : null);
            }
        });
        return citas;
    }

    private static String paraLike(String s) {
        return (s == null || s.isBlank()) ? null : s.toLowerCase();
    }

    private static String soloBlanco(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    /**
     * El front pide ordenar por "metodoPago", que no es un campo de Cita sino del ultimo Pago:
     * se traduce al alias del JOIN de la consulta (mUlt). El resto de ordenes son rutas reales
     * de la entidad y pasan tal cual.
     */
    private org.springframework.data.domain.Pageable traducirOrden(org.springframework.data.domain.Pageable pageable) {
        if (pageable == null || pageable.getSort().isUnsorted()) return pageable;
        org.springframework.data.domain.Sort traducido = org.springframework.data.domain.Sort.by(
                pageable.getSort().stream()
                        .map(o -> "metodoPago".equals(o.getProperty()) ? new org.springframework.data.domain.Sort.Order(o.getDirection(), "mUlt.nombre") : o)
                        .toList());
        return org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), traducido);
    }

    public List<CitaDTO> findByFiltros(LocalDateTime fechaInicio, LocalDateTime fechaFin, String terapeuta) {
        String terapeutaFiltro = (terapeuta == null || terapeuta.isBlank()) ? null : terapeuta.toLowerCase();
        return citaRepository.findByFiltrosProjected(fechaInicio, fechaFin, terapeutaFiltro, null, null, false, null, null, null,
                null, null, true, List.of(-1L),
                org.springframework.data.domain.Pageable.unpaged()).getContent();
    }

    public Optional<CitaDTO> findById(Long id) {
        return citaRepository.findByIdProjected(id);
    }

    public List<CitaDTO> findByPaciente(Long pacienteId) {
        // Con quien la edito por ultima vez y quien registro su atencion: el Excel del historial
        // del paciente sale de aqui, y esas dos columnas se piden en todas sus hojas.
        return conQuienLaToco(citaRepository.findByPacienteIdProjected(pacienteId));
    }

    /** Cuántas citas de un lote de "citas masivas" faltan/ya se atendieron/se cancelaron/faltan por crear. */
    public LoteResumenDTO resumenLote(String loteMasivoId) {
        List<Cita> citas = citaRepository.findByLoteMasivoIdAndEliminadoFalse(loteMasivoId);
        int total = citas.size();
        int atendidas = (int) citas.stream()
                .filter(c -> c.getEstado() != null && "ASISTIDA".equals(c.getEstado().getKey())).count();
        int canceladas = (int) citas.stream()
                .filter(c -> c.getEstado() != null && esCancelado(c.getEstado().getKey())).count();
        int pendientes = total - atendidas - canceladas;
        Integer totalPlaneado = citas.stream().map(Cita::getLoteTotalPlaneado)
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        Integer faltanPorCrear = totalPlaneado != null ? Math.max(0, totalPlaneado - (total - canceladas)) : null;
        return new LoteResumenDTO(loteMasivoId, total, atendidas, pendientes, canceladas, totalPlaneado, faltanPorCrear);
    }

    // ── Cuanto habria que devolver ────────────────────────────────────────────
    //
    // La pregunta llega siempre igual y siempre con prisa: el paciente pago un paquete de diez
    // sesiones, vino a cinco y quiere su dinero. Se resolvia a mano con (10 - 5) x precio, que
    // falla por los dos lados: el precio puede cambiar de una sesion a otra, y parte de lo
    // cobrado puede no estar sobre ninguna cita. Ver PorDevolverDTO para el desglose.

    /**
     * Lo que habria que devolverle a un paciente si dejara todo hoy.
     *
     * Suma sus tres origenes: lo cobrado sobre citas que siguen sin darse, lo que entro a sus
     * paquetes y no llego a repartirse a ninguna cita, y el saldo que ya tenia a favor.
     */
    public PorDevolverDTO porDevolverDePaciente(Long pacienteId) {
        Object[] fila = primeraFila(citaRepository.cobradoDeSesionesSinDarPorPaciente(
                pacienteId, EstadosDeCita.YA_NO_ES_UNA_SESION_POR_DAR));

        BigDecimal sinRepartir = BigDecimal.ZERO;
        for (Tratamiento t : tratamientoRepository.findByPacienteId(pacienteId)) {
            sinRepartir = sinRepartir.add(sinRepartirDe(t));
        }

        BigDecimal saldo = pacienteRepository.findById(pacienteId)
                .map(Paciente::getSaldoAFavor).orElse(BigDecimal.ZERO);

        return new PorDevolverDTO(cuantas(fila), cuanto(fila), sinRepartir, saldo);
    }

    /**
     * Lo mismo acotado a un paquete.
     *
     * Sin el saldo a favor del paciente: ese no es dinero de este paquete y sumarlo aqui lo
     * contaria otra vez en cada paquete que tenga abierto.
     */
    public PorDevolverDTO porDevolverDeTratamiento(Long tratamientoId) {
        Object[] fila = primeraFila(citaRepository.cobradoDeSesionesSinDarPorTratamiento(
                tratamientoId, EstadosDeCita.YA_NO_ES_UNA_SESION_POR_DAR));
        BigDecimal sinRepartir = tratamientoRepository.findById(tratamientoId)
                .map(this::sinRepartirDe).orElse(BigDecimal.ZERO);
        return new PorDevolverDTO(cuantas(fila), cuanto(fila), sinRepartir, BigDecimal.ZERO);
    }

    /**
     * Lo que se cobro al paquete y no esta sobre ninguna de sus citas.
     *
     * Con piso en cero: si el reparto dejo sobre las citas mas de lo que dice totalCobrado, el
     * descuadre es real pero no es dinero por devolver, y restar a ciegas lo taparia con un
     * numero negativo. Eso lo denuncia el cuadre, que es su trabajo.
     */
    private BigDecimal sinRepartirDe(Tratamiento t) {
        if (t == null || t.getId() == null) return BigDecimal.ZERO;
        BigDecimal cobrado = t.getTotalCobrado() != null ? t.getTotalCobrado() : BigDecimal.ZERO;
        BigDecimal aplicado = citaRepository.aplicadoAlasCitasDelTratamiento(t.getId());
        if (aplicado == null) aplicado = BigDecimal.ZERO;
        return cobrado.subtract(aplicado).max(BigDecimal.ZERO);
    }

    // Las tres de abajo solo desenvuelven el [COUNT, SUM] de las consultas. Una agregacion sin
    // GROUP BY devuelve una fila siempre, pero SUM sobre cero filas devuelve null, no cero.
    private Object[] primeraFila(List<Object[]> filas) {
        return filas != null && !filas.isEmpty() ? filas.get(0) : null;
    }

    private long cuantas(Object[] fila) {
        return fila != null && fila[0] instanceof Number n ? n.longValue() : 0L;
    }

    private BigDecimal cuanto(Object[] fila) {
        return fila != null && fila[1] instanceof BigDecimal b ? b : BigDecimal.ZERO;
    }

    /** No se puede pasar del total planeado del lote — las citas ya canceladas no cuentan
     *  (cancelar libera cupo para crear una de reemplazo, igual que un paquete). */
    private void validarCupoLote(String loteMasivoId, Integer totalPlaneado) {
        if (totalPlaneado == null) return;
        long activas = citaRepository.findByLoteMasivoIdAndEliminadoFalse(loteMasivoId).stream()
                .filter(c -> c.getEstado() == null || !esCancelado(c.getEstado().getKey()))
                .count();
        if (activas >= totalPlaneado) {
            throw new IllegalArgumentException("Este grupo ya tiene todas sus citas creadas (" + activas + "/" + totalPlaneado + ").");
        }
    }

    /**
     * Corrección administrativa de una cita ya atendida. La edición normal prohíbe cambiar el
     * terapeuta, el tipo de terapia o el horario de una cita ASISTIDA, y esa regla se mantiene:
     * esto es la excepción explícita para quien tiene rol ADMIN, pensada para arreglar cargas
     * mal hechas, no para reescribir la agenda.
     *
     * No se revalida la disponibilidad del terapeuta: la sesión ya ocurrió, chequear cupos y
     * solapes contra un horario pasado bloquearía correcciones legítimas sin proteger nada.
     *
     * Todo lo que cambia queda en cita_historial con el motivo.
     */
    @Transactional
    public Optional<CitaDTO> corregirAtencion(Long id, com.therateam.therateam.dto.CorreccionAtencionRequest req) {
        return citaRepository.findById(id).map(cita -> {
            String estadoKey = cita.getEstado() != null ? cita.getEstado().getKey() : null;
            if (!"ASISTIDA".equals(estadoKey)) {
                throw new IllegalArgumentException(
                        "Esta corrección es solo para citas ya atendidas. Para el resto, usa la edición normal de la cita.");
            }

            List<String> cambios = new java.util.ArrayList<>();

            if (req.getTerapeutaId() != null
                    && (cita.getTerapeuta() == null || !req.getTerapeutaId().equals(cita.getTerapeuta().getId()))) {
                Terapeuta nuevo = terapeutaRepository.findById(req.getTerapeutaId())
                        .orElseThrow(() -> new IllegalArgumentException("Terapeuta no encontrado: " + req.getTerapeutaId()));
                exigirTerapeutaActivo(nuevo);
                cambios.add("terapeuta: " + nombreTerapeuta(cita.getTerapeuta()) + " -> " + nombreTerapeuta(nuevo));
                cita.setTerapeuta(nuevo);
            }

            if (req.getTipoTerapiaKey() != null && !req.getTipoTerapiaKey().isBlank()) {
                TipoTerapia nuevo = tipoTerapiaRepository.findByKey(req.getTipoTerapiaKey())
                        .orElseThrow(() -> new IllegalArgumentException("Tipo de terapia no encontrado: " + req.getTipoTerapiaKey()));
                String actual = cita.getTipoTerapia() != null ? cita.getTipoTerapia().getKey() : null;
                if (!nuevo.getKey().equals(actual)) {
                    cambios.add("tipo de terapia: " + (actual != null ? actual : "-") + " -> " + nuevo.getKey());
                    cita.setTipoTerapia(nuevo);
                }
            }

            if (req.getPrecio() != null && req.getPrecio().compareTo(cita.getPrecio() != null ? cita.getPrecio() : BigDecimal.ZERO) != 0) {
                cambios.add("precio: " + cita.getPrecio() + " -> " + req.getPrecio());
                cita.setPrecio(req.getPrecio());
                // Bajar el precio por debajo de lo ya cobrado deja dinero colgando en la cita:
                // vuelve al saldo a favor del paciente. Antes que derivar el estado, para que lo
                // derive sobre el importe ya corregido.
                devolverExcedenteDePrecio(cita, req.getPrecio());
                // El estado de pago se deriva del precio: si cambia el precio y no se recalcula,
                // una cita cobrada entera puede quedar figurando como PAGADA debiendo plata.
                aplicarEstadoPagoDerivado(cita, req.getPrecio());
            }

            if (req.getMetodoPagoId() != null) {
                // Delegado en PagoService: cambiar el metodo no es cambiar una etiqueta — mueve
                // el dinero de columna en el arqueo y tiene que quedar en el libro. Aqui se hacia
                // a mano y se quedaba corto: no recalculaba trajo_dinero, asi que un cobro
                // corregido a "Sin pago" seguia sumando al cajon.
                String cambio = pagoService.corregirMetodo(cobroDeLaCita(cita.getId()), req.getMetodoPagoId());
                if (cambio != null) cambios.add(cambio);
            }

            if (cambios.isEmpty()) return toDTO(cita);

            Cita guardada = citaRepository.save(cita);
            registrarCorreccion(guardada, cambios, req.getMotivo());
            return toDTO(guardada);
        });
    }

    /**
     * Cambia el metodo de pago de una cita, este atendida o no.
     *
     * Aparte de corregirAtencion a proposito: aquella es la excepcion para reescribir una sesion
     * ya dada —terapeuta, tipo, precio— y exige que la cita este ASISTIDA. Equivocarse de medio
     * al cobrar no tiene nada que ver con eso y pasa sobre todo en citas que aun no ocurrieron,
     * que es cuando se cobra. Atarlo a ASISTIDA dejaba sin arreglo el caso mas comun.
     *
     * Queda en el historial de la cita igual que el resto de correcciones.
     */
    @Transactional
    public Optional<CitaDTO> corregirMetodoDePago(Long id, Long metodoPagoId, String motivo) {
        return citaRepository.findById(id).map(cita -> {
            String cambio = pagoService.corregirMetodo(cobroDeLaCita(cita.getId()), metodoPagoId);
            if (cambio != null) registrarCorreccion(cita, List.of(cambio), motivo);
            return toDTO(cita);
        });
    }

    private Pago cobroDeLaCita(Long citaId) {
        return pagoService.ultimoCobroDeLaCita(citaId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Esta cita no tiene ningún pago registrado, así que no hay método de pago que corregir."));
    }

    private String nombreTerapeuta(Terapeuta t) {
        if (t == null || t.getUsuario() == null) return "-";
        return t.getUsuario().getNombre() + " " + t.getUsuario().getApellido();
    }

    /**
     * Un terapeuta dado de baja no puede recibir citas nuevas.
     *
     * Se llama solo cuando el terapeuta se esta ELIGIENDO —cita nueva, o cambio a uno distinto
     * del que ya tenia la cita—. Nunca al reprogramar o editar dejando al mismo: si lo
     * bloqueara ahi, las citas que quedaron colgando de alguien que acaba de salir de la
     * clinica no se podrian ni mover de hora, que es justo lo que hay que hacer con ellas.
     */
    private void exigirTerapeutaActivo(Terapeuta t) {
        if (t != null && Boolean.FALSE.equals(t.getActivo())) {
            throw new IllegalArgumentException(
                    nombreTerapeuta(t) + " figura de baja — no se le pueden asignar citas nuevas. "
                            + "Si volvió a la clínica, reactívalo desde Terapeutas.");
        }
    }

    /** Deja la corrección en el historial de la cita — el estado no cambia, cambia el contenido. */
    private void registrarCorreccion(Cita cita, List<String> cambios, String motivo) {
        CitaHistorial h = new CitaHistorial();
        h.setCita(cita);
        h.setEstadoAnterior(cita.getEstado());
        h.setEstadoNuevo(cita.getEstado());
        h.setFechaAnterior(cita.getFechaInicio());
        h.setFechaNueva(cita.getFechaInicio());
        h.setCanal("CORRECCION");
        String detalle = "Corrección de atención — " + String.join("; ", cambios);
        if (motivo != null && !motivo.isBlank()) detalle += " · Motivo: " + motivo.trim();
        h.setMotivo(detalle.length() > 500 ? detalle.substring(0, 500) : detalle);
        citaHistorialRepository.save(h);
    }

    /**
     * El POST /api/citas crudo. Una cita que llega con cuenta de credito en el cuerpo tiene que
     * pasar por las mismas reglas que los otros tres caminos: el permiso, el no-autocredito y el
     * amarre del paciente.
     *
     * Sin esto, el camino mas directo del API seria tambien el unico sin control: bastaria mandar
     * {"cuentaCredito":{"id":5}} para colgarle una deuda a cualquiera.
     */
    public Cita save(Cita cita) {
        if (cita.getCuentaCredito() != null && cita.getCuentaCredito().getId() != null) {
            cuentaCreditoService.aplicarACita(cita, cita.getCuentaCredito().getId());
        }
        return citaRepository.save(cita);
    }

    /**
     * La clave del estado que viene en el cuerpo de un PUT.
     *
     * El front lo manda como {"estado": {"id": 9}} para que Hibernate resuelva la FK, así que la
     * entidad que llega trae el id y el resto en null: leer getKey() daba siempre null. Eso hacía
     * que al editar una cita ASISTIDA sin cambiarle el estado se creyera que salía de ASISTIDA y
     * se borrara su atención clínica. Se resuelve contra el catálogo.
     */
    private String keyDelEstado(CatEstadoCita estado) {
        if (estado == null) return null;
        if (estado.getKey() != null) return estado.getKey();
        return estado.getId() == null ? null
                : catEstadoCitaRepository.findById(estado.getId()).map(CatEstadoCita::getKey).orElse(null);
    }

    /** List.of() lanza NullPointerException al preguntarle por null, y aquí la clave puede faltar. */
    private static boolean esCancelado(String estadoKey) {
        return estadoKey != null && ESTADOS_CANCELADOS.contains(estadoKey);
    }

    /** Transaccional porque al salir de ASISTIDA se borra la atención y se reajusta el paquete:
     *  o pasa todo, o no pasa nada. */
    @Transactional
    public Optional<Cita> update(Long id, Cita data) {
        return citaRepository.findById(id).map(e -> {
            Long terapeutaOriginalId = e.getTerapeuta() != null ? e.getTerapeuta().getId() : null;
            LocalDateTime inicioOriginal = e.getFechaInicio();
            LocalDateTime finOriginal = e.getFechaFin();
            String estadoOriginalKey = e.getEstado() != null ? e.getEstado().getKey() : null;

            if (data.getPaciente() != null) e.setPaciente(data.getPaciente());
            e.setTerapeuta(data.getTerapeuta());
            e.setModalidad(data.getModalidad());
            // Reprogramar (cambiar fecha/hora) una cita ya atendida no tiene sentido — la atención
            // clínica ya quedó registrada contra ese horario. Sí se permite reprogramar citas
            // pagadas o parcialmente pagadas mientras no se hayan atendido todavía.
            boolean fechaCambio = !java.util.Objects.equals(inicioOriginal, data.getFechaInicio())
                    || !java.util.Objects.equals(finOriginal, data.getFechaFin());
            // Mover de hora una cita ya atendida esta permitido: casi siempre es corregir una
            // carga mal hecha, y prohibirlo obligaba a deshacer la atencion entera para arreglar
            // un dedazo. Queda anotado en el historial (ver mas abajo) para que el cambio de una
            // cita ya cerrada nunca sea invisible.
            //
            // Lo que NO se relaja es el dinero: precio, pagos y estado de pago siguen con sus
            // reglas, para que no se puedan reescribir importes de dias ya cuadrados.

            e.setFechaInicio(data.getFechaInicio());
            e.setFechaFin(data.getFechaFin());
            e.setDuracionMinutos(data.getDuracionMinutos());

            // Cambiar el tipo de terapia solo mientras no haya atencion registrada: una vez
            // atendida, la nota clinica quedo asociada a ese tipo. Antes ni siquiera se aplicaba,
            // asi que la edicion respondia OK y el cambio se perdia.
            String tipoOriginal = e.getTipoTerapia() != null ? e.getTipoTerapia().getKey() : null;
            if (data.getTipoTerapiaKey() != null && !data.getTipoTerapiaKey().isBlank()) {
                tipoTerapiaRepository.findByKey(data.getTipoTerapiaKey()).ifPresent(e::setTipoTerapia);
            }
            boolean tipoCambio = !java.util.Objects.equals(
                    tipoOriginal, e.getTipoTerapia() != null ? e.getTipoTerapia().getKey() : null);
            // Salir de ASISTIDA deshace lo que hizo el registro de la atención: si no, la atención
            // quedaba huérfana (visible en el perfil del paciente) y la sesión seguía contando como
            // atendida en su paquete.
            String estadoNuevoKey = keyDelEstado(data.getEstado());

            // Anular NO es un cambio de estado más: devuelve el dinero, libera la sesión y exige
            // un motivo. Cuando "cancelada" era una opción del desplegable, elegirla desde aquí se
            // saltaba todo eso y dejaba la cita muerta con el pago aplicado. Se atiende por
            // /anular, que es el único camino que hace las tres cosas.
            if (esCancelado(estadoNuevoKey) && !esCancelado(estadoOriginalKey)) {
                throw new IllegalArgumentException(
                        "Para anular una cita usa el botón Anular: hay que resolver el pago e indicar el motivo.");
            }

            // Lo mismo con reprogramar: marcarla a mano dejaba la cita muerta en su hora vieja sin
            // crear la nueva, y sin decir a dónde se movió ni por qué.
            if ("REPROGRAMADA".equals(estadoNuevoKey) && !"REPROGRAMADA".equals(estadoOriginalKey)) {
                throw new IllegalArgumentException(
                        "Para mover una cita usa el botón Reprogramar: hay que indicar la nueva fecha y el motivo.");
            }

            if ("ASISTIDA".equals(estadoOriginalKey) && !"ASISTIDA".equals(estadoNuevoKey)) {
                revertirAtencion(e);
            }

            // DESCONTADA solo tiene sentido mientras la cita sea una inasistencia. Si se la saca
            // de NO_ASISTIO (se corrige el estado porque el paciente si vino, por ejemplo), ese
            // dinero vuelve a ser el cobro normal de la sesion y el estado de pago vuelve a
            // derivarse del precio. Sin esto, la cita quedaba "Programada / Descontada".
            if ("NO_ASISTIO".equals(estadoOriginalKey) && !"NO_ASISTIO".equals(estadoNuevoKey)
                    && e.getEstadoPago() != null && "DESCONTADA".equals(e.getEstadoPago().getKey())) {
                aplicarEstadoPagoDerivado(e, e.getPrecio());
            }

            e.setEstado(data.getEstado());
            e.setLinkVideollamada(data.getLinkVideollamada());
            e.setNotasPrevias(data.getNotasPrevias());
            e.setRecordatorioEnviado(data.getRecordatorioEnviado());
            if (data.getTipoRecurrencia() != null) e.setTipoRecurrencia(data.getTipoRecurrencia());
            // El frontend solo manda este campo si el usuario tiene permiso de edición en Citas
            // (el mismo MODULO_CITAS_EDITAR que exige el PUT) — si no viene, se preserva el
            // precio ya guardado.
            //
            // El estado de pago se DERIVA del precio, asi que cambiarlo sin recalcular dejaba
            // citas mintiendo: subir el precio de una cita ya cobrada la mantenia en PAGADA
            // aunque quedara saldo por cobrar, y la deuda desaparecia de la vista.
            if (data.getPrecio() != null) {
                BigDecimal precioAnterior = e.getPrecio();
                e.setPrecio(data.getPrecio());
                boolean precioCambio = precioAnterior == null
                        || precioAnterior.compareTo(data.getPrecio()) != 0;
                if (precioCambio && data.getPrecio().compareTo(BigDecimal.ZERO) > 0) {
                    devolverExcedenteDePrecio(e, data.getPrecio());
                    aplicarEstadoPagoDerivado(e, data.getPrecio());
                }
            }

            TipoTerapia tipo = e.getTipoTerapia() != null ? e.getTipoTerapia()
                    : (e.getSesion() != null && e.getSesion().getTratamiento() != null
                        ? e.getSesion().getTratamiento().getTipoTerapia() : null);
            Integer maxPacientes = tipo != null ? tipo.getMaxPacientes() : null;

            // Editar NO revalida la jornada del terapeuta (ver validarDentroDeJornada): la cita ya
            // existe y moverla a una hora fuera de su horario habitual es una decisión de la
            // clínica. El cupo sí se revisa, porque meter a un paciente de más en un bloque lleno
            // no es una decisión, es un error. Y si ni el terapeuta ni el horario cambiaron, no
            // hay nada que revisar: el cupo de ese bloque ya lo contaba a él mismo.
            Long terapeutaNuevoId = e.getTerapeuta() != null ? e.getTerapeuta().getId() : null;
            boolean sinCambioDeHorario = java.util.Objects.equals(terapeutaOriginalId, terapeutaNuevoId)
                    && java.util.Objects.equals(inicioOriginal, e.getFechaInicio())
                    && java.util.Objects.equals(finOriginal, e.getFechaFin());
            if (!sinCambioDeHorario) {
                validarCupo(e.getTerapeuta(), e.getFechaInicio(), e.getFechaFin(), maxPacientes, id);
            }
            validarPacienteDisponible(e.getPaciente(), e.getFechaInicio(), e.getFechaFin(), id);

            // No se puede marcar una cita como atendida sin ningún pago registrado — evita que
            // quede "Asistida" una sesión que nunca se cobró, lo que rompería la cobranza del
            // paquete o de la cita suelta. Ojo: `e.getEstado()` acá puede ser un objeto "cascarón"
            // (Jackson solo deserializó el id desde `{"estado":{"id":X}}`), así que su key real se
            // resuelve por id en vez de confiar en getKey() directo, que vendría null.
            if (e.getEstado() != null && e.getEstado().getId() != null) {
                String estadoKey = catEstadoCitaRepository.findById(e.getEstado().getId())
                        .map(CatEstadoCita::getKey).orElse(null);
                if ("ASISTIDA".equals(estadoKey)) {
                    String estadoPagoKey = e.getEstadoPago() != null ? e.getEstadoPago().getKey() : null;
                    if (!tieneDineroAplicado(estadoPagoKey)) {
                        throw new IllegalArgumentException(
                                "No se puede marcar la cita como Asistida sin un pago registrado — registra al menos un abono primero.");
                    }
                }
            }

            // Tocar una cita YA ATENDIDA deja constancia. La edicion normal permite corregirla
            // (antes habia que deshacer la atencion entera por un dedazo en la hora), pero un
            // cambio sobre algo ya cerrado no puede ser invisible: si alguien pregunta por que
            // esta atencion figura a otra hora, el historial lo responde.
            if ("ASISTIDA".equals(estadoOriginalKey) && (fechaCambio || tipoCambio)) {
                CitaHistorial h = new CitaHistorial();
                h.setCita(e);
                h.setEstadoAnterior(e.getEstado());
                h.setEstadoNuevo(e.getEstado());
                h.setFechaAnterior(inicioOriginal);
                h.setFechaNueva(e.getFechaInicio());
                h.setCanal("EDICION");
                h.setMotivo("Se edito una cita ya atendida"
                        + (fechaCambio ? " — cambio de horario" : "")
                        + (tipoCambio ? " — cambio de tipo de terapia" : ""));
                citaHistorialRepository.save(h);
            }

            Cita guardada = citaRepository.save(e);
            // Editarle la hora a una cita de paquete puede adelantarla o atrasarla respecto de
            // sus hermanas, y entonces el numero de sesion deja de seguir al calendario. Ver
            // SesionRepository#renumerarPorFechaDeCita.
            if (fechaCambio && guardada.getSesion() != null && guardada.getSesion().getTratamiento() != null) {
                sesionRepository.renumerarPorFechaDeCita(guardada.getSesion().getTratamiento().getId());
            }
            return guardada;
        });
    }

    /**
     * Pone o quita la marca de asistencia de una cita.
     *
     * Solo escribe tres columnas: que se marco, quien y cuando. NO cambia el estado de la cita,
     * no mueve dinero y no toca el paquete — para eso estan registrar la atencion, anotar la
     * inasistencia y anular, que siguen por su camino. Esto es el dato que piden los reportes.
     *
     * `valor` vacio o null borra la marca, que es como se corrige haberla puesto mal.
     */
    @Transactional
    public Optional<CitaDTO> marcarAsistencia(Long id, String valor) {
        String limpio = valor != null && !valor.isBlank() ? valor.trim().toUpperCase() : null;
        if (limpio != null && !MARCAS_VALIDAS.contains(limpio)) {
            throw new IllegalArgumentException(
                    "Marca no valida: " + limpio + ". Solo ASISTIO, NO_ASISTIO o NO_MARCO.");
        }
        Long quien = SecurityUtils.currentUserId();
        return citaRepository.findById(id).map(c -> {
            c.setMarca(limpio);
            if (limpio == null) {
                c.setMarcaPor(null);
                c.setMarcaEn(null);
            } else {
                c.setMarcaEn(LocalDateTime.now());
                if (quien != null) usuarioRepository.findById(quien).ifPresent(c::setMarcaPor);
            }
            return toDTO(citaRepository.save(c));
        });
    }

    private static final java.util.Set<String> MARCAS_VALIDAS =
            java.util.Set.of("ASISTIO", "NO_ASISTIO", "NO_MARCO");

    /**
     * Eliminación lógica: marca la cita como eliminada en vez de borrar la fila. El pago, el
     * historial y la atención clínica quedan intactos (dinero y auditoría no deben desaparecer
     * solo porque se borró la cita) — desaparece de agendas y listados porque esas consultas ya
     * filtran `eliminado = false`. Si la cita era de un paquete, se libera la sesión para que se
     * pueda volver a programar.
     */
    @Transactional
    public boolean delete(Long id) {
        return citaRepository.findById(id).map(c -> {
            c.setEliminado(true);
            citaRepository.save(c);
            sesionRepository.desvincularCitaActiva(id);
            return true;
        }).orElse(false);
    }

    /**
     * Anula la cita (queda ANULADA con su motivo, visible en agendas como anulada, y libera
     * el horario/sesión) y resuelve el dinero según `tipoDevolucion`:
     * - "SALDO" (default): el monto ya aplicado se retira de la deuda pero no desaparece, pasa a
     *   quedar como saldo a favor del paciente para su próxima cita/paquete.
     * - "DINERO": se revierte la deuda y se registra una devolución (auditable, el pago original
     *   nunca se borra); no genera saldo a favor.
     * Si la cita es de un paquete, el dinero se descuenta del `totalCobrado` del tratamiento (no
     * hay un Pago 1:1 con la sesión — puede estar repartido entre varios). `metodoId` es opcional:
     * solo se usa para el registro de devolución de una cita de paquete cuando no se puede inferir
     * del historial de pagos del tratamiento.
     * No se puede anular una cita ya ASISTIDA (para eso hay que deshacer la atención primero).
     */
    @Transactional
    public Optional<CitaDTO> anular(Long id, String tipoDevolucion, Long metodoId, String motivo) {
        String motivoLimpio = exigirMotivo(motivo, "anulación");
        return citaRepository.findById(id).map(cita -> {
            validarAnulable(cita);
            anularCitaInterna(cita, tipoDevolucion, metodoId, motivoLimpio);
            Cita saved = citaRepository.save(cita);
            sesionRepository.desvincularCitaActiva(id);
            return toDTO(saved);
        });
    }

    /**
     * El motivo es obligatorio: sin él la anulación no dice nada.
     *
     * Antes el "por qué" vivía en el estado (por paciente / por clínica) y siempre estaba, aunque
     * fuera a grandes rasgos. Al pasarlo a texto, dejarlo opcional sería cambiarlo por nada.
     *
     * Lo comparten anular y reprogramar; `queSeHace` es solo para que el aviso nombre lo que se
     * está haciendo.
     */
    private static String exigirMotivo(String motivo, String queSeHace) {
        if (motivo == null || motivo.isBlank()) {
            throw new IllegalArgumentException("Indica el motivo de la " + queSeHace + ".");
        }
        String limpio = motivo.trim();
        return limpio.length() > 255 ? limpio.substring(0, 255) : limpio;
    }

    /**
     * Anula TODAS las citas pendientes (no ASISTIDA, no ya canceladas) de un paquete, con el mismo
     * criterio de devolución que {@link #anular}. Las sesiones ya atendidas no se tocan.
     *
     * Y después deja el paquete del tamaño que de verdad tuvo, que es la mitad que faltaba.
     *
     * La deuda del paciente se lee como «lo que vale el paquete menos lo que se le cobró», y
     * devolverle el dinero baja lo cobrado. Si el paquete siguiera diciendo que son diez
     * sesiones, al paciente le quedaría una deuda por el importe exacto que se le acaba de
     * devolver: se le devolvían S/ 440 y el sistema pasaba a decir que debía S/ 440. Un
     * reembolso no puede crear una deuda.
     */
    @Transactional
    public List<CitaDTO> anularPaquete(Long tratamientoId, String tipoDevolucion, Long metodoId, String motivo) {
        String motivoLimpio = exigirMotivo(motivo, "anulación");
        Tratamiento tratamiento = tratamientoRepository.findById(tratamientoId)
                .orElseThrow(() -> new IllegalArgumentException("Paquete no encontrado: " + tratamientoId));
        List<CitaDTO> resultado = new java.util.ArrayList<>();
        int sesionesQueSiguenEnPie = 0;
        for (Sesion s : sesionRepository.findByTratamientoIdWithCita(tratamientoId)) {
            Cita cita = s.getCitaActiva();
            // Sesión que nunca llegó a agendarse —su horario chocaba, por ejemplo—: no queda en
            // pie, y lo que se cobró por ella sale abajo, con el resto del sobrante.
            if (cita == null) continue;
            String estadoActual = cita.getEstado() != null ? cita.getEstado().getKey() : null;
            // La que ya se dio se cobra y cuenta. La ya anulada no vuelve: su dinero salió en su
            // momento, y el paquete se está cerrando, así que nadie la va a reprogramar.
            if ("ASISTIDA".equals(estadoActual)) { sesionesQueSiguenEnPie++; continue; }
            if (esCancelado(estadoActual)) continue;

            anularCitaInterna(cita, tipoDevolucion, metodoId, motivoLimpio);
            Cita saved = citaRepository.save(cita);
            sesionRepository.desvincularCitaActiva(cita.getId());
            resultado.add(toDTO(saved));
        }
        cerrarPaqueteAnulado(tratamiento, sesionesQueSiguenEnPie, tipoDevolucion, metodoId);
        return resultado;
    }

    /**
     * Deja el paquete anulado en lo que acabó siendo: las sesiones que se dieron, y nada más.
     *
     * Lo que sobre se devuelve. El sobrante es lo cobrado por encima de lo que el paquete acabó
     * valiendo, y aparece siempre que no toda sesión cobrada llegó a tener cita. El caso que lo
     * destapó: un paquete de diez sesiones, cobrado entero, del que solo se pudieron agendar
     * ocho —las otras dos chocaban con citas que el paciente ya tenía—. Al anularlo se devolvían
     * las ocho y las dos restantes se quedaban cobradas para siempre, sin cita a la que
     * pertenecer y sin nadie que las reclamara.
     *
     * Sale por el mismo camino que eligió quien anuló: en dinero o como saldo a favor.
     */
    private void cerrarPaqueteAnulado(Tratamiento t, int sesionesQueSiguenEnPie,
                                      String tipoDevolucion, Long metodoId) {
        // Nunca por debajo de lo que el paquete ya lleva gastado: «sesiones pendientes» se
        // calcula restando las dos, y dejarlo en negativo diría un disparate. Se vuelve a
        // contar en vez de leer el campo: la base lo acaba de recalcular y la entidad cargada
        // puede traer el número de antes (ver Tratamiento.sesionesUsadas).
        long gastadas = sesionRepository.contarSesionesUsadas(t.getId());
        t.setTotalSesiones((int) Math.max(sesionesQueSiguenEnPie, gastadas));

        BigDecimal precio = t.getPrecioPorSesion() != null ? t.getPrecioPorSesion() : BigDecimal.ZERO;
        BigDecimal loQueVale = precio.multiply(BigDecimal.valueOf(t.getTotalSesiones()));
        BigDecimal cobrado = t.getTotalCobrado() != null ? t.getTotalCobrado() : BigDecimal.ZERO;
        BigDecimal sobra = cobrado.subtract(loQueVale);

        if (sobra.compareTo(BigDecimal.ZERO) > 0) {
            t.setTotalCobrado(cobrado.subtract(sobra));
            String concepto = "Devolución por anulación del paquete " + t.getNombre()
                    + " — sesiones cobradas que no se llegaron a dar";
            if ("DINERO".equalsIgnoreCase(tipoDevolucion)) {
                Long metodoResuelto = metodoId != null ? metodoId
                        : pagoService.metodoMasRecienteDelTratamiento(t.getId());
                pagoService.crearDevolucionManual(t.getPaciente(), t, null, sobra, metodoResuelto, concepto);
            } else {
                // Mismo criterio que en una sesión suelta: si al paquete nunca entró dinero de
                // verdad, no se le regala crédito al paciente — pero la deuda se libera igual.
                boolean loPagoElPaciente = pagoService.elPaqueteRecibioDinero(t.getId());
                if (loPagoElPaciente) sumarSaldoAFavor(t.getPaciente(), sobra, concepto, null);
                libro.anulacionAFavor(t.getPaciente() != null ? t.getPaciente().getId() : null,
                        null, sobra, loPagoElPaciente ? sobra : BigDecimal.ZERO,
                        null, t.getId(), concepto);
            }
        }

        // El paquete se acabó: que lo diga, en vez de seguir figurando Activo sin sesiones.
        catEstadoTratamientoRepository.findByKey("CANCELADO").ifPresent(t::setEstado);
        tratamientoRepository.save(t);
    }

    private void validarAnulable(Cita cita) {
        String estadoActual = cita.getEstado() != null ? cita.getEstado().getKey() : null;
        if ("ASISTIDA".equals(estadoActual)) {
            throw new IllegalArgumentException("No se puede anular una cita que ya fue atendida.");
        }
        if (esCancelado(estadoActual)) {
            throw new IllegalArgumentException("Esta cita ya está anulada.");
        }
        // La original de una reprogramación ya no tiene dinero ni sesión: anularla no devolvería
        // nada y dejaría sin explicación a la cita nueva, que sí sigue en pie.
        if ("REPROGRAMADA".equals(estadoActual)) {
            throw new IllegalArgumentException("Esta cita ya se reprogramó. Anula la cita nueva.");
        }
    }

    /** Revierte el dinero de una cita (suelta o de paquete) y la deja ANULADA con su motivo. */
    private void anularCitaInterna(Cita cita, String tipoDevolucion, Long metodoId, String motivo) {
        revertirDinero(cita, "DINERO".equalsIgnoreCase(tipoDevolucion), metodoId, "anulación");

        CatEstadoCita anulada = catEstadoCitaRepository.findByKey("ANULADA")
                .orElseThrow(() -> new IllegalStateException("No existe el estado ANULADA en el catálogo."));
        CatEstadoCita estadoPrevio = cita.getEstado();
        cita.setEstado(anulada);
        cita.setMotivoEstado(motivo);
        registrarAnulacion(cita, estadoPrevio, anulada, motivo);
    }

    /**
     * Devuelve el dinero de una cita a su paciente, sin tocar el estado de la cita.
     *
     * Lo usan la anulacion y la inasistencia con devolucion: son dos hechos distintos pero el
     * dinero se mueve igual, y duplicar esto era la forma segura de que un dia dejaran de
     * coincidir. `porQue` solo nombra el hecho en el historial de saldo del paciente.
     */
    @Transactional
    public void revertirDinero(Cita cita, boolean devolverComoDinero, Long metodoId, String porQue) {
        // Se toma la foto ANTES de mover nada: con esto se sabe despues si de verdad habia
        // dinero que resolver y si al paciente le quedo algo a favor. Ver marcarQueSeHizo.
        BigDecimal habiaCobrado = cita.getMontoPagado() != null ? cita.getMontoPagado() : BigDecimal.ZERO;
        BigDecimal saldoAntes = saldoDe(cita.getPaciente());

        if (cita.getSesion() != null && cita.getSesion().getTratamiento() != null) {
            // Cita de paquete: el pago está contra el tratamiento (repartido entre sesiones), no
            // hay un Pago propio de esta cita — se revierte por monto, no por fila de Pago.
            Tratamiento tratamiento = cita.getSesion().getTratamiento();
            BigDecimal montoDeEstaSesion = cita.getMontoPagado() != null ? cita.getMontoPagado() : BigDecimal.ZERO;
            if (montoDeEstaSesion.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal totalCobrado = tratamiento.getTotalCobrado() != null ? tratamiento.getTotalCobrado() : BigDecimal.ZERO;
                tratamiento.setTotalCobrado(totalCobrado.subtract(montoDeEstaSesion).max(BigDecimal.ZERO));
                elPaqueteDejaDeCobrarEsaSesion(tratamiento);
                tratamientoRepository.save(tratamiento);

                // Y los cobros del paquete dejan de declarar que aplican ese dinero.
                //
                // Aqui no hay un Pago por sesion —el cobro del paquete esta repartido entre
                // varias—, asi que se retira de los cobros del paquete, del mas reciente hacia
                // atras. Falta esta mitad era lo que descuadraba: total_cobrado bajaba y la suma
                // de los pagos se quedaba arriba, en las dos ramas. La de DINERO tampoco se
                // salvaba por crear su fila de devolucion: esa fila nace con monto_aplicado en 0
                // y no resta nada. Ver PagoService.retirarDeLoAplicado.
                pagoService.retirarDeLoAplicado(pagoRepository.findByTratamientoId(tratamiento.getId()),
                        montoDeEstaSesion, !devolverComoDinero);

                if (devolverComoDinero) {
                    Long metodoResuelto = metodoId != null ? metodoId : pagoService.metodoMasRecienteDelTratamiento(tratamiento.getId());
                    String numeroSesion = cita.getSesion().getNumero() != null ? " #" + cita.getSesion().getNumero() : "";
                    pagoService.crearDevolucionManual(cita.getPaciente(), tratamiento, cita, montoDeEstaSesion, metodoResuelto,
                            "Devolución por " + porQue + " de sesión" + numeroSesion + " del paquete " + tratamiento.getNombre());
                } else {
                    String numeroSesion = cita.getSesion().getNumero() != null ? " #" + cita.getSesion().getNumero() : "";
                    String motivo = capitalizar(porQue) + " de sesión" + numeroSesion
                            + " del paquete " + tratamiento.getNombre();
                    // Al paquete le entró dinero (en efectivo o del saldo del propio paciente):
                    // esta sesión le vuelve a favor. Si no, no se crea crédito de la nada.
                    boolean loPagoElPaciente = pagoService.elPaqueteRecibioDinero(tratamiento.getId());
                    if (loPagoElPaciente) {
                        sumarSaldoAFavor(cita.getPaciente(), montoDeEstaSesion, motivo, cita);
                    }
                    libro.anulacionAFavor(cita.getPaciente() != null ? cita.getPaciente().getId() : null,
                            null, montoDeEstaSesion,
                            loPagoElPaciente ? montoDeEstaSesion : java.math.BigDecimal.ZERO,
                            cita.getId(), tratamiento.getId(), motivo);
                }
                // Si al paquete nunca entro dinero (se "cobro" con "Sin pago" o "Paquete"), la
                // sesion se deja sin pago igual pero NO se genera saldo: devolver algo que no
                // se recibio es crear credito de la nada. Mismo criterio que en las citas
                // sueltas, en PagoService.revertirComoSaldoAFavor.
            }
            cita.setMontoPagado(BigDecimal.ZERO);
            cita.setEstadoPago(catEstadoPagoCitaRepository.findByKey("SIN_PAGO").orElse(null));
        } else {
            // Cita suelta: usa los Pagos ligados directamente a ella.
            for (Pago pago : pagoRepository.findByCitaId(cita.getId())) {
                // Los pagos ya son devoluciones o cobros adicionales — no se vuelven a procesar.
                if (Boolean.TRUE.equals(pago.getEsDevolucion()) || Boolean.TRUE.equals(pago.getEsAdicional())) continue;
                if (devolverComoDinero) {
                    pagoService.devolver(pago.getId());
                } else {
                    pagoService.revertirComoSaldoAFavor(pago.getId(),
                            capitalizar(porQue) + " de cita — el pago quedó a favor");
                }
            }
            citaRepository.save(cita);
        }

        marcarQueSeHizoConElDinero(cita, devolverComoDinero, habiaCobrado, saldoAntes);
    }

    /**
     * Una sesión cuyo dinero sale del paquete sale con él: el paquete deja de cobrarla.
     *
     * La deuda del paciente se lee en todas las pantallas como «lo que vale el paquete menos lo
     * cobrado», y el valor del paquete es sus sesiones por el precio. Devolver el dinero de una
     * sesión baja lo cobrado y dejaba el valor intacto, así que el paquete pasaba a reclamar
     * justo lo que se acababa de devolver: se le devolvían S/ 50 a un paciente y el sistema
     * decía que debía S/ 50. Un reembolso no puede crear una deuda — el mismo error que ya se
     * arregló al anular un paquete entero (ver {@link #cerrarPaqueteAnulado}), que aquí seguía
     * vivo para una sesión suelta.
     *
     * Baja de una en una, no por el importe devuelto: lo que cambia es que la sesión no se va a
     * dar, y eso vale una sesión aunque lo cobrado fuera parcial. Un paquete de 2 sesiones de
     * S/ 50 con S/ 30 cobrados sobre la primera, al anularla y devolver los S/ 30, queda en una
     * sesión de S/ 50 por cobrar: que es lo que el paciente tiene pendiente de verdad.
     *
     * Nunca por debajo de lo gastado: «sesiones pendientes» se calcula restando las dos y
     * dejarlo en negativo diría un disparate.
     *
     * Solo se llama cuando había dinero sobre la sesión. Anular una sesión que nadie pagó no
     * mueve el tamaño del paquete: ahí no hay reembolso que lo justifique, el hueco se queda
     * libre y se puede volver a agendar, que es como se ha usado siempre.
     *
     * Y si se queda sin ninguna, el paquete se acabó: se marca Cancelado, igual que al anular el
     * paquete entero (ver {@link #cerrarPaqueteAnulado}). No es cosmético — un paquete Activo con
     * cero sesiones no se puede cerrar desde la pantalla, porque el formulario exige al menos una
     * y rechaza el guardado aunque lo único que se esté cambiando sea el estado. Pasó de verdad:
     * a una paciente se le devolvieron las cinco sesiones de su paquete y quedó así.
     */
    private void elPaqueteDejaDeCobrarEsaSesion(Tratamiento t) {
        int total = t.getTotalSesiones() != null ? t.getTotalSesiones() : 0;
        long gastadas = sesionRepository.contarSesionesUsadas(t.getId());
        t.setTotalSesiones((int) Math.max(total - 1, gastadas));

        if (t.getTotalSesiones() == 0) {
            catEstadoTratamientoRepository.findByKey("CANCELADO").ifPresent(t::setEstado);
        }
    }

    private BigDecimal saldoDe(Paciente paciente) {
        if (paciente == null || paciente.getId() == null) return BigDecimal.ZERO;
        return pacienteRepository.findById(paciente.getId())
                .map(p -> p.getSaldoAFavor() != null ? p.getSaldoAFavor() : BigDecimal.ZERO)
                .orElse(BigDecimal.ZERO);
    }

    /**
     * Deja dicho en la cita QUE se hizo con su dinero, no solo que ya no lo tiene.
     *
     * Las dos salidas —devolver o dejarlo a favor— acababan en SIN_PAGO. Es verdad a medias: la
     * cita ya no tiene dinero aplicado, pero el dato que hace falta despues es el otro, si
     * aquello salio del cajon o si el paciente tiene un credito esperandolo. En el listado las
     * dos filas se leian igual y habia que entrar a Pagos a buscar si existia una devolucion.
     *
     * «A favor» solo se escribe si al paciente le subio el saldo de verdad. Un paquete cobrado
     * con «Sin pago» no genera credito —no entro un sol—, y marcarlo asi mandaria a recepcion a
     * buscar un saldo que no existe. En ese caso se queda en SIN_PAGO, que es lo que paso.
     */
    private void marcarQueSeHizoConElDinero(Cita cita, boolean devolverComoDinero,
                                            BigDecimal habiaCobrado, BigDecimal saldoAntes) {
        if (habiaCobrado == null || habiaCobrado.compareTo(BigDecimal.ZERO) <= 0) return;

        String key;
        if (devolverComoDinero) {
            key = "DEVUELTO";
        } else {
            key = saldoDe(cita.getPaciente()).compareTo(saldoAntes) > 0 ? "A_FAVOR" : "SIN_PAGO";
        }
        catEstadoPagoCitaRepository.findByKey(key).ifPresent(cita::setEstadoPago);
        cita.setMontoPagado(BigDecimal.ZERO);
        citaRepository.save(cita);
    }

    /**
     * Hay dinero aplicado AHORA mismo en la cita.
     *
     * No es «distinto de SIN_PAGO», que es como estaba escrito: una cita anulada y DEVUELTA
     * tampoco tiene dinero encima, y con la comparacion vieja pasaba por cobrada —se la podia
     * marcar Asistida despues de haberle devuelto el dinero al paciente.
     */
    private static boolean tieneDineroAplicado(String estadoPagoKey) {
        return "PAGADA".equals(estadoPagoKey)
            || "PARCIAL".equals(estadoPagoKey)
            || "DESCONTADA".equals(estadoPagoKey)
            // A_CREDITO no es dinero aplicado: es dinero que la clinica decidio esperar, con un
            // titular que responde. Cuenta aqui porque esta lista contesta "se puede marcar
            // Asistida", y el sentido de la regla es que no quede atendida una sesion que nadie
            // va a cobrar. Una cita a credito SI se va a cobrar, y se sabe a quien.
            //
            // Era el bloqueo que no dejaba salida al caso de la clinica: sin esta linea, el
            // familiar del terapeuta se atiende y la cita no se puede cerrar, que es lo que
            // empujaba a cobrar un efectivo que no entro o a dejarla en Programada para siempre.
            || "A_CREDITO".equals(estadoPagoKey);
    }

    private static String capitalizar(String t) {
        return (t == null || t.isEmpty()) ? "" : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    /**
     * Deja la anulación en cita_historial, además del motivo que queda en la propia cita.
     *
     * Los dos sitios dicen cosas distintas: la cita responde "por qué está anulada" de un vistazo
     * y el historial, "quién la anuló, cuándo y desde qué estado". Perder el segundo dejaría sin
     * rastro una operación que mueve dinero.
     */
    private void registrarAnulacion(Cita cita, CatEstadoCita anterior, CatEstadoCita nuevo, String motivo) {
        CitaHistorial h = new CitaHistorial();
        h.setCita(cita);
        h.setEstadoAnterior(anterior);
        h.setEstadoNuevo(nuevo);
        h.setFechaAnterior(cita.getFechaInicio());
        h.setFechaNueva(cita.getFechaInicio());
        h.setCanal("ANULACION");
        h.setMotivo(motivo);
        citaHistorialRepository.save(h);
    }

    /**
     * Mueve una cita a otro momento: la original se queda donde estaba, marcada REPROGRAMADA y con
     * su motivo, y nace una cita nueva que hereda todo lo demás y apunta a ella.
     *
     * POR QUÉ DOS CITAS Y NO CAMBIARLE LA FECHA: cambiar la fecha borra el pasado. Nadie puede
     * responder después "¿cuándo era esta cita y por qué se movió?", que es justo lo que se
     * pregunta cuando un paciente reclama o cuando hay que contar cuánto se reprograma.
     *
     * EL DINERO VIAJA CON LA CITA. Si estaba pagada, el pago queda contra la cita nueva: si se
     * quedara en la original, la nueva aparecería sin pagar y se le cobraría dos veces al
     * paciente. Reprogramar no mueve dinero, solo cambia a qué cita está aplicado.
     *
     * La sesión del paquete también pasa a la cita nueva: es la misma sesión contratada, no una
     * de más.
     */
    @Transactional
    public CitaDTO reprogramar(Long id, com.therateam.therateam.dto.ReprogramarCitaRequest req) {
        String motivo = exigirMotivo(req.getMotivo(), "reprogramación");
        Cita original = citaRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Cita no encontrada: " + id));

        String estadoActual = original.getEstado() != null ? original.getEstado().getKey() : null;
        if ("ASISTIDA".equals(estadoActual)) {
            throw new IllegalArgumentException("No se puede reprogramar una cita que ya fue atendida.");
        }
        if (esCancelado(estadoActual)) {
            throw new IllegalArgumentException("Esta cita está anulada: no se puede reprogramar.");
        }
        if ("REPROGRAMADA".equals(estadoActual)) {
            throw new IllegalArgumentException("Esta cita ya se reprogramó. Reprograma la cita nueva.");
        }
        if (req.getFechaInicio() == null) {
            throw new IllegalArgumentException("Indica la nueva fecha y hora.");
        }

        Terapeuta terapeuta = req.getTerapeutaId() != null
                ? terapeutaRepository.findById(req.getTerapeutaId())
                        .orElseThrow(() -> new IllegalArgumentException("Terapeuta no encontrado: " + req.getTerapeutaId()))
                : original.getTerapeuta();

        // Mover de hora una cita del terapeuta que ya tenia siempre se puede, aunque este de
        // baja; cambiarla a otro que esta de baja, no.
        Long terapeutaAnteriorId = original.getTerapeuta() != null ? original.getTerapeuta().getId() : null;
        if (terapeuta != null && !terapeuta.getId().equals(terapeutaAnteriorId)) {
            exigirTerapeutaActivo(terapeuta);
        }

        int duracion = req.getDuracionMinutos() != null ? req.getDuracionMinutos()
                : (original.getDuracionMinutos() != null ? original.getDuracionMinutos() : 45);
        LocalDateTime inicio = req.getFechaInicio();
        LocalDateTime fin = req.getFechaFin() != null ? req.getFechaFin() : inicio.plusMinutes(duracion);

        validarFechaNoPasada(inicio);

        TipoTerapia tipo = original.getTipoTerapia() != null ? original.getTipoTerapia()
                : (original.getSesion() != null && original.getSesion().getTratamiento() != null
                    ? original.getSesion().getTratamiento().getTipoTerapia() : null);
        // Reprogramar es mover una cita que ya existe, asi que tampoco revalida la jornada del
        // terapeuta (mismo criterio que editar; ver validarDentroDeJornada). Si lo hiciera, el
        // boton "Reprogramar" chocaria contra el muro que la edicion ya no tiene.
        //
        // Se excluye la original de las dos validaciones que si corren: está a punto de dejar de
        // ocupar su hueco, y sin excluirla una cita no se podría mover treinta minutos porque
        // chocaría consigo misma.
        validarCupo(terapeuta, inicio, fin, tipo != null ? tipo.getMaxPacientes() : null, id);
        validarPacienteDisponible(original.getPaciente(), inicio, fin, id);

        Cita nueva = new Cita();
        nueva.setPaciente(original.getPaciente());
        nueva.setTerapeuta(terapeuta);
        nueva.setTipoTerapia(original.getTipoTerapia());
        nueva.setModalidad(original.getModalidad());
        nueva.setSesion(original.getSesion());
        nueva.setPrecio(original.getPrecio());
        nueva.setMontoPagado(original.getMontoPagado());
        nueva.setEstadoPago(original.getEstadoPago());
        nueva.setNotasPrevias(original.getNotasPrevias());
        nueva.setLinkVideollamada(original.getLinkVideollamada());
        nueva.setTipoRecurrencia(original.getTipoRecurrencia());
        nueva.setFechaInicio(inicio);
        nueva.setFechaFin(fin);
        nueva.setDuracionMinutos(duracion);
        nueva.setRecordatorioEnviado(false);
        nueva.setReprogramacionDe(original);
        nueva.setEstado(catEstadoCitaRepository.findByKey("PROGRAMADA")
                .orElseThrow(() -> new IllegalStateException("No existe el estado PROGRAMADA en el catálogo.")));
        Cita guardada = citaRepository.save(nueva);

        // Lo que el libro le atribuye HOY a la cita vieja, antes de mover nada. Se mira aqui y
        // no despues porque despues los pagos ya apuntan a la cita nueva.
        //
        // Las citas de paquete quedan fuera: ahi el libro anota contra el tratamiento, no contra
        // la cita, asi que no hay ninguna linea de cita que mover y el tratamiento no cambia.
        BigDecimal atribuido = original.getSesion() == null
                ? lineaRepository.cubiertoDeLaCita(original.getId())
                : BigDecimal.ZERO;

        // Los pagos pasan a la cita nueva. Las devoluciones y los cobros adicionales se quedan
        // donde ocurrieron: son movimientos cerrados, no el pago de esta sesión.
        for (Pago pago : pagoRepository.findByCitaId(original.getId())) {
            if (Boolean.TRUE.equals(pago.getEsDevolucion()) || Boolean.TRUE.equals(pago.getEsAdicional())) continue;
            pago.setCita(guardada);
            pagoRepository.save(pago);
        }

        // Y el libro se entera de que el dinero cambio de cita. Sin esto, sus lineas seguian
        // nombrando a la cita vieja y el reconciliador cantaba dos diferencias por cada
        // reprogramacion: la vieja cobrada sin dinero y la nueva con dinero sin cobrar.
        if (atribuido != null && atribuido.signum() > 0) {
            libro.reprogramacion(
                    original.getPaciente() != null ? original.getPaciente().getId() : null,
                    original.getId(), guardada.getId(), atribuido,
                    "Reprogramación de la cita #" + original.getId()
                            + " a la #" + guardada.getId() + " — " + motivo);
        }

        if (original.getSesion() != null) {
            Sesion sesion = original.getSesion();
            sesion.setCitaActiva(guardada);
            sesionRepository.save(sesion);
            // Mover una cita puede cambiar el orden en que pasan las sesiones del paquete: si la
            // quinta se adelanta al martes, pasa a ser la primera y el resto corre. Ver
            // SesionRepository#renumerarPorFechaDeCita.
            if (sesion.getTratamiento() != null) {
                sesionRepository.renumerarPorFechaDeCita(sesion.getTratamiento().getId());
                // La cita nueva de la reprogramacion ocupa el lugar de la vieja: si no se
                // llevo el dinero consigo, esta sesion queda en cero con el paquete ya
                // cobrado. Ver RepartoPaqueteService.
                repartoPaquete.reconciliar(sesion.getTratamiento().getId());
            }
        }

        CatEstadoCita reprogramada = catEstadoCitaRepository.findByKey("REPROGRAMADA")
                .orElseThrow(() -> new IllegalStateException("No existe el estado REPROGRAMADA en el catálogo."));
        CatEstadoCita estadoPrevio = original.getEstado();
        original.setEstado(reprogramada);
        original.setMotivoEstado(motivo);
        original.setMontoPagado(BigDecimal.ZERO);
        original.setEstadoPago(catEstadoPagoCitaRepository.findByKey("SIN_PAGO").orElse(null));
        original.setSesion(null);
        citaRepository.save(original);

        CitaHistorial h = new CitaHistorial();
        h.setCita(original);
        h.setEstadoAnterior(estadoPrevio);
        h.setEstadoNuevo(reprogramada);
        h.setFechaAnterior(original.getFechaInicio());
        h.setFechaNueva(inicio);
        h.setCanal("REPROGRAMACION");
        h.setMotivo(motivo);
        citaHistorialRepository.save(h);

        return toDTO(guardada);
    }

    private void sumarSaldoAFavor(Paciente paciente, BigDecimal monto) {
        sumarSaldoAFavor(paciente, monto, "Anulación de cita", null);
    }

    private void sumarSaldoAFavor(Paciente paciente, BigDecimal monto, String motivo, Cita citaOrigen) {
        if (paciente == null || paciente.getId() == null || monto.compareTo(BigDecimal.ZERO) <= 0) return;
        pacienteRepository.findById(paciente.getId()).ifPresent(p -> {
            BigDecimal saldo = p.getSaldoAFavor() != null ? p.getSaldoAFavor() : BigDecimal.ZERO;
            BigDecimal nuevo = saldo.add(monto);
            p.setSaldoAFavor(nuevo);
            pacienteRepository.save(p);
            saldoMovimientoService.registrar(p, monto, nuevo, motivo, citaOrigen, null);
        });
    }

    /**
     * Da la sesión donde debe engancharse una cita nueva de este paquete. Si una sesión anterior
     * quedó libre (su cita fue anulada — {@link #anularCitaInterna} desvincula pero no borra la
     * Sesion), se reutiliza esa en vez de crear una nueva; así anular de verdad libera cupo para
     * reprogramar. Si no hay ninguna libre, se crea. En los dos casos hace falta que el paquete
     * tenga sitio: nunca más sesiones ocupadas que las que el paquete dice tener (evita que un
     * paquete de 5 termine con 6 sesiones agendadas y 5 cobradas).
     */
    private Sesion obtenerOCrearSesionDisponible(Tratamiento tratamiento) {
        List<Sesion> sesiones = sesionRepository.findByTratamientoId(tratamiento.getId());

        // El tope se mide por sesiones OCUPADAS, no por filas de sesion. Son lo mismo mientras
        // nadie anula nada: cada fila tiene su cita. Dejan de serlo cuando una sesion se anula
        // con devolucion y el paquete deja de cobrarla (ver elPaqueteDejaDeCobrarEsaSesion): la
        // fila se queda ahi, libre, y contando filas el hueco se volvia a llenar — un paquete
        // que acababa de bajar a 1 sesion aceptaba una cita nueva y volvia a tener 2, cobrando
        // una sola. Contando ocupadas, el hueco liberado solo se reutiliza si el paquete
        // todavia tiene sitio.
        int totalSesiones = tratamiento.getTotalSesiones() != null ? tratamiento.getTotalSesiones() : 0;
        long ocupadas = sesiones.stream().filter(s -> s.getCitaActiva() != null).count();
        if (ocupadas >= totalSesiones) {
            throw new IllegalArgumentException("El paquete ya tiene sus " + totalSesiones
                    + " sesiones agendadas. Si el paciente va a tener otra, subele el total al paquete.");
        }

        Optional<Sesion> libre = sesiones.stream()
                .filter(s -> s.getCitaActiva() == null)
                .min(java.util.Comparator.comparing(Sesion::getNumero));
        if (libre.isPresent()) return libre.get();

        CatEstadoSesion estadoSesion = estadoSesionInicial();
        Sesion nueva = new Sesion();
        nueva.setTratamiento(tratamiento);
        nueva.setNumero(sesiones.size() + 1);
        nueva.setEstado(estadoSesion);
        return sesionRepository.save(nueva);
    }

    /**
     * Si el paquete ya tiene cobrado (por un pago anticipado, total o parcial) lo suficiente
     * para cubrir la sesión número `numeroSesion`, la cita nace PAGADA sin necesidad de un
     * Pago nuevo — el dinero ya entró antes, esto solo refleja que esa sesión puntual ya
     * está cubierta por el precio total del paquete pagado hasta ahora.
     */
    private CatEstadoPagoCita estadoPagoAutomatico(Tratamiento tratamiento, int numeroSesion) {
        BigDecimal precio = tratamiento.getPrecioPorSesion() != null ? tratamiento.getPrecioPorSesion() : BigDecimal.ZERO;
        BigDecimal totalCobrado = tratamiento.getTotalCobrado() != null ? tratamiento.getTotalCobrado() : BigDecimal.ZERO;
        int sesionesCubiertas = precio.compareTo(BigDecimal.ZERO) > 0
                ? totalCobrado.divide(precio, 0, RoundingMode.DOWN).intValue()
                : 0;

        // No comparamos por número de sesión (una sesión anterior pudo quedar SIN_PAGO por su
        // cuenta, ej. porque se registró antes de que llegara este pago) — contamos cuántos
        // "cupos" pagados ya se usaron y si queda alguno libre para esta sesión nueva.
        long cuposYaUsados = sesionRepository.findByTratamientoId(tratamiento.getId()).stream()
                .filter(s -> s.getNumero() != null && s.getNumero() < numeroSesion)
                .filter(s -> s.getCitaActiva() != null && s.getCitaActiva().getEstadoPago() != null
                        && "PAGADA".equals(s.getCitaActiva().getEstadoPago().getKey()))
                .count();

        String key = cuposYaUsados < sesionesCubiertas ? "PAGADA" : "SIN_PAGO";
        return catEstadoPagoCitaRepository.findByKey(key).orElse(null);
    }

    /** Actualiza solo el estado_pago de una cita por key (SIN_PAGO, PARCIAL, PAGADA) */
    public Optional<CitaDTO> actualizarEstadoPago(Long id, String key) {
        return citaRepository.findById(id).map(cita -> {
            CatEstadoPagoCita estadoPago = catEstadoPagoCitaRepository.findByKey(key).orElse(null);
            cita.setEstadoPago(estadoPago);
            return toDTO(citaRepository.save(cita));
        });
    }

    /**
     * Crea cita a partir de paciente_id. Si se indica tratamientoId (paquete elegido
     * explícitamente), engancha la cita a la siguiente sesión de ese paquete. Si no,
     * es una cita normal e independiente — NO se crea ningún paquete/tratamiento.
     */
    @Transactional
    public CitaDTO crearRapida(CitaRapidaRequest req) {
        validarFechaNoPasada(req.getFechaInicio());

        Paciente paciente = pacienteRepository.findById(req.getPacienteId())
                .orElseThrow(() -> new IllegalArgumentException("Paciente no encontrado: " + req.getPacienteId()));

        Terapeuta terapeuta = terapeutaRepository.findById(req.getTerapeutaId())
                .orElseThrow(() -> new IllegalArgumentException("Terapeuta no encontrado: " + req.getTerapeutaId()));
        exigirTerapeutaActivo(terapeuta);

        TipoTerapia tipoTerapiaDirecta = null;
        if (req.getTipoTerapiaId() != null) {
            tipoTerapiaDirecta = tipoTerapiaRepository.findById(req.getTipoTerapiaId()).orElse(null);
        }

        Tratamiento tratamiento = null;
        Sesion sesion = null;
        int siguienteNumero = 0;

        if (req.getTratamientoId() != null) {
            tratamiento = tratamientoRepository.findById(req.getTratamientoId())
                    .orElseThrow(() -> new IllegalArgumentException("Tratamiento no encontrado: " + req.getTratamientoId()));

            sesion = obtenerOCrearSesionDisponible(tratamiento);
            siguienteNumero = sesion.getNumero();
        }

        TipoTerapia tipoParaCapacidad = tratamiento != null && tratamiento.getTipoTerapia() != null
                ? tratamiento.getTipoTerapia() : tipoTerapiaDirecta;
        validarDisponibilidad(terapeuta, req.getFechaInicio(), req.getFechaFin(),
                tipoParaCapacidad != null ? tipoParaCapacidad.getMaxPacientes() : null, null);
        validarPacienteDisponible(paciente, req.getFechaInicio(), req.getFechaFin(), null);

        CatEstadoCita estadoCita = null;
        if (req.getEstadoCitaId() != null) {
            estadoCita = catEstadoCitaRepository.findById(req.getEstadoCitaId()).orElse(null);
        }
        if (estadoCita == null) {
            estadoCita = catEstadoCitaRepository.findByKey("PROGRAMADA")
                    .orElseGet(() -> catEstadoCitaRepository.findAll().stream().findFirst().orElse(null));
        }

        CatModalidad modalidad = null;
        if (req.getModalidadId() != null) {
            modalidad = catModalidadRepository.findById(req.getModalidadId()).orElse(null);
        }

        BigDecimal precio = req.getPrecioPorSesion() != null ? req.getPrecioPorSesion()
                : (tratamiento != null ? tratamiento.getPrecioPorSesion() : null);

        // Estado de pago inicial: PAGADA si el paquete ya cubre esta sesión (pago anticipado);
        // si es cita normal (sin paquete), SIN_PAGO (se actualiza igual si crearPago=true y pagadoInmediato=true).
        Cita cita = new Cita();
        cita.setPaciente(paciente);
        cita.setTipoTerapia(tipoParaCapacidad);
        cita.setPrecio(precio);
        cita.setSesion(sesion);
        cita.setTerapeuta(terapeuta);
        cita.setModalidad(modalidad);
        cita.setEstado(estadoCita);
        cita.setEstadoPago(tratamiento != null
                ? estadoPagoAutomatico(tratamiento, siguienteNumero)
                : catEstadoPagoCitaRepository.findByKey("SIN_PAGO").orElse(null));
        cita.setFechaInicio(req.getFechaInicio());
        cita.setFechaFin(req.getFechaFin());
        cita.setDuracionMinutos(req.getDuracionMinutos());
        cita.setNotasPrevias(req.getNotasPrevias());
        cita.setLinkVideollamada(req.getLinkVideollamada());
        cita.setTipoRecurrencia(req.getTipoRecurrencia() != null ? req.getTipoRecurrencia() : "EVENTUAL");

        // A credito: deja la cita en A_CREDITO y la deuda a cargo del titular de la cuenta.
        // Va antes del save para que el estado de pago se guarde ya correcto, y despues del
        // setEstadoPago de arriba para que mande sobre el SIN_PAGO por omision.
        cuentaCreditoService.aplicarACita(cita, req.getCuentaCreditoId());

        cita = citaRepository.save(cita);

        if (sesion != null) {
            sesion.setCitaActiva(cita);
            sesionRepository.save(sesion);
            // La sesion nueva no tiene por que ser la ultima en el calendario: se puede estar
            // rellenando un hueco anterior. Ver SesionRepository#renumerarPorFechaDeCita.
            sesionRepository.renumerarPorFechaDeCita(tratamiento.getId());
            // Y que el dinero ya cobrado del paquete llegue a esta sesion. Una sesion que nace
            // despues de que el paquete ya cobro se queda en cero y nadie vuelve a repartir:
            // la cita sale SIN_PAGO aunque el paciente no deba nada, y encima queda imposible
            // de cobrar. Ver RepartoPaqueteService.
            repartoPaquete.reconciliar(tratamiento.getId());
        }

        // Crear pago si se solicitó
        if (req.isCrearPago()) {
            cita = crearPagoParaCita(cita, tratamiento, paciente, req);
        }

        return toDTO(cita);
    }

    /**
     * Cobra la cita en el mismo momento de crearla (POST /api/citas/rapida con crearPago).
     *
     * `tratamiento` puede ser null: una cita suelta se cobra contra su propio precio y no toca
     * ningun paquete.
     *
     * Lo que se cobra se topa en lo que se debe, y lo que sobre queda a favor del paciente.
     * Antes no: el importe entraba entero en la cita y en el total cobrado del paquete sin
     * compararlo con el precio, asi que cobrar S/ 30 por una cita de S/ 25 dejaba la cita
     * valiendo 25 con 30 encima, y esos 5 no llegaban al saldo de nadie. Es el mismo dinero
     * atrapado que {@link #devolverExcedenteDePrecio} vino a arreglar por el otro lado —ahi al
     * bajarle el precio despues, aqui al cobrar de mas desde el principio—, y por eso se cierra
     * igual: con el saldo a favor, su movimiento y su asiento.
     *
     * Tampoco llegaba al libro: este cobro creaba su fila de Pago y ningun asiento, asi que el
     * reconciliador veia dinero cobrado sin contrapartida. Ahora pasa por libro.cobro como
     * cualquier otro.
     *
     * No se usa el saldo que el paciente ya tuviera: se le cobra lo que se teclea, igual que
     * antes. Gastarle el credito por su cuenta es lo que no debe pasar nunca sin que alguien lo
     * pida (ver PagoService#save y `saldoAAplicar`).
     */
    private Cita crearPagoParaCita(Cita cita, Tratamiento tratamiento, Paciente paciente,
                                    CitaRapidaRequest req) {
        // Sin pago inmediato no hay nada cobrado, asi que no se registra ningun cobro.
        //
        // Antes se grababa un Pago por el precio entero y la cita se dejaba en SIN_PAGO: la fila
        // decia que habian entrado S/ 30 y la cita que no se habia pagado nada. Ese dinero
        // fantasma entraba en los totales del dia por un lado y en ningun sitio por el otro. Un
        // Pago es dinero que llego; "pendiente" no es un estado que pueda tener.
        //
        // Y el estado de pago se deja como lo dejo quien creo la cita: en un paquete que ya
        // tiene cobrada esa sesion es PAGADA, y sobreescribirlo con SIN_PAGO la ponia a deber
        // algo que ya estaba pagado.
        if (!req.isPagadoInmediato()) return cita;

        BigDecimal monto = req.getPrecioCita() != null
                ? req.getPrecioCita()
                : (cita.getPrecio() != null ? cita.getPrecio()
                    : (tratamiento != null && tratamiento.getPrecioPorSesion() != null
                        ? tratamiento.getPrecioPorSesion() : BigDecimal.ZERO));
        monto = monto != null ? monto.max(BigDecimal.ZERO) : BigDecimal.ZERO;

        CatMetodoPago metodo = null;
        if (req.getMetodoPagoId() != null) {
            metodo = catMetodoPagoRepository.findById(req.getMetodoPagoId()).orElse(null);
        }

        // Cuanto se puede cobrar: lo que debe la cita y, si es de un paquete, lo que le quede por
        // cobrar al paquete. Misma regla que PagoService#save — la deuda de una sesion nunca es
        // mas que la del paquete entero.
        BigDecimal precioReferencia = cita.getPrecio() != null
                && cita.getPrecio().compareTo(BigDecimal.ZERO) > 0
                ? cita.getPrecio()
                : (tratamiento != null && tratamiento.getPrecioPorSesion() != null
                    ? tratamiento.getPrecioPorSesion() : BigDecimal.ZERO);
        BigDecimal yaPagado = cita.getMontoPagado() != null ? cita.getMontoPagado() : BigDecimal.ZERO;
        BigDecimal deuda = precioReferencia.subtract(yaPagado).max(BigDecimal.ZERO);
        if (tratamiento != null) {
            BigDecimal porSesion = tratamiento.getPrecioPorSesion() != null
                    ? tratamiento.getPrecioPorSesion() : BigDecimal.ZERO;
            int sesiones = tratamiento.getTotalSesiones() != null ? tratamiento.getTotalSesiones() : 0;
            BigDecimal cobrado = tratamiento.getTotalCobrado() != null
                    ? tratamiento.getTotalCobrado() : BigDecimal.ZERO;
            deuda = deuda.min(porSesion.multiply(BigDecimal.valueOf(sesiones))
                    .subtract(cobrado).max(BigDecimal.ZERO));
        }
        // Una cita suelta sin precio que se cobra toma el importe como precio, igual que al
        // cobrarla desde la pantalla de pagos: es la unica lectura posible cuando no hay otro
        // total contra el que comparar, y deja la cita cuadrada en vez de imposible de cobrar.
        if (tratamiento == null && precioReferencia.compareTo(BigDecimal.ZERO) <= 0
                && monto.compareTo(BigDecimal.ZERO) > 0) {
            cita.setPrecio(monto);
            deuda = monto;
        }

        BigDecimal aplicado = monto.min(deuda);
        BigDecimal sobra    = monto.subtract(aplicado);
        // Un cobro sin dinero detras ("Sin pago", "Paquete") solo deja constancia de lo que
        // cubre: no se le puede reconocer un excedente que el paciente nunca puso, y registrar
        // mas de lo aplicado dejaria el asiento sin cuadrar.
        boolean conDinero = metodo != null && metodo.cuentaEnCajaOEsDinero();
        if (!conDinero) {
            monto = aplicado;
            sobra = BigDecimal.ZERO;
        }

        BigDecimal saldoPrevio = paciente.getSaldoAFavor() != null
                ? paciente.getSaldoAFavor() : BigDecimal.ZERO;

        Pago pago = new Pago();
        pago.setTratamiento(tratamiento);
        pago.setPaciente(paciente);
        pago.setCita(cita);
        pago.setMetodo(metodo);
        pago.setMontoRecibido(monto);
        pago.setMontoAplicado(aplicado);
        // saldo_generado no es el excedente: es el saldo con el que el paciente se queda. El que
        // ya tenia no se toca —no se le consume credito— y encima se le suma lo que sobro.
        pago.setSaldoPrevio(saldoPrevio);
        pago.setSaldoGenerado(saldoPrevio.add(sobra));
        Pago guardado = pagoRepository.save(pago);

        if (tratamiento != null) {
            BigDecimal cobrado = tratamiento.getTotalCobrado() != null
                    ? tratamiento.getTotalCobrado() : BigDecimal.ZERO;
            tratamiento.setTotalCobrado(cobrado.add(aplicado));
            tratamientoRepository.save(tratamiento);
        }

        // El monto cobrado tambien se guarda en la cita, no solo en la fila de Pago.
        //
        // Faltaba: la cita quedaba marcada PAGADA con monto_pagado en 0, y es ese campo el que
        // leen la anulacion (para saber cuanto devolver) y la reprogramacion (para llevarse el
        // dinero a la cita nueva). Cobrado por "Registrar pago" si se llenaba, porque ese camino
        // pasa por PagoService; cobrado al crear la cita, no.
        cita.setMontoPagado(yaPagado.add(aplicado));
        // Derivado, no elegido: si se cobro menos de lo que vale, la cita queda PARCIAL y la
        // deuda se sigue viendo. Marcarla PAGADA de oficio la cerraba debiendo.
        aplicarEstadoPagoDerivado(cita, cita.getPrecio());

        if (sobra.compareTo(BigDecimal.ZERO) > 0) {
            sumarSaldoAFavor(paciente, sobra,
                    "Pagó de más en " + describirCita(cita) + " — el excedente queda a favor", cita);
        }
        libro.cobro(guardado);
        return citaRepository.save(cita);
    }

    /**
     * Deshace el registro de la atención de una cita que deja de estar ASISTIDA: borra la atención,
     * devuelve su sesión a PENDIENTE y descuenta la sesión atendida del paquete. Es la operación
     * inversa exacta de AtencionClinicaService.registrar().
     */
    /**
     * Estado con el que nace una sesión y al que vuelve si se deshace su atención. El catálogo real
     * usa "PENDIENTE_AGENDAR" (no existe ninguna key "PENDIENTE"), y el fallback cubre instalaciones
     * con otro catálogo cargado.
     */
    private CatEstadoSesion estadoSesionInicial() {
        return catEstadoSesionRepository.findByKey("PENDIENTE_AGENDAR")
                .or(() -> catEstadoSesionRepository.findByKey("PENDIENTE"))
                .orElseGet(() -> catEstadoSesionRepository.findAll().stream().findFirst().orElse(null));
    }

    private void revertirAtencion(Cita cita) {
        atencionClinicaRepository.findByCitaId(cita.getId()).ifPresent(atencion -> {
            // Las métricas no tienen cascade desde AtencionClinica, así que hay que borrarlas
            // primero o el flush falla por FK huérfana — mismo orden que usa registrar().
            atencionMetricaRepository.deleteByAtencionId(atencion.getId());
            atencionClinicaRepository.delete(atencion);
        });

        Sesion sesion = cita.getSesion();
        if (sesion == null) return;

        CatEstadoSesion estadoInicial = estadoSesionInicial();
        if (estadoInicial != null) {
            sesion.setEstado(estadoInicial);
            sesionRepository.save(sesion);
        }

        // Lo que el paquete lleva gastado no se resta aquí: la cita está saliendo de ASISTIDA y
        // la base lo recalcula sola (ver Tratamiento.sesionesUsadas).
    }

    private Paciente buscarOCrearPaciente(PacienteInput input) {
        if (input == null) return null;
        if (input.getDni() != null && !input.getDni().isBlank()) {
            Optional<Paciente> existente = pacienteRepository.findByDni(input.getDni());
            if (existente.isPresent()) return existente.get();
        }
        Paciente nuevo = new Paciente();
        nuevo.setDni(input.getDni());
        nuevo.setNombre(input.getNombre());
        nuevo.setApellido(input.getApellido());
        nuevo.setTelefono(input.getTelefono());
        nuevo.setCorreo(input.getCorreo());
        // El alta rapida desde Citas tambien recoge fecha de nacimiento y apoderado: sin esto,
        // registrar un menor desde la agenda saltaba la validacion que si aplica en Pacientes.
        nuevo.setFechaNacimiento(input.getFechaNacimiento());
        nuevo.setDniApoderado(input.getDniApoderado());
        nuevo.setNombreApoderado(input.getNombreApoderado());
        nuevo.setCelularApoderado(input.getCelularApoderado());
        // Pasa por PacienteService (no el repository directo) para que también se le cree su cuenta de acceso.
        return pacienteService.save(nuevo);
    }

    @Transactional
    public List<CitaDTO> crearConPaciente(CitaConPacienteRequest req) {
        validarFechaNoPasada(req.getFechaInicio());

        Terapeuta terapeuta = null;
        if (req.getTerapeutaNombre() != null && !req.getTerapeutaNombre().isBlank()) {
            List<Terapeuta> matches = terapeutaRepository.findByNombreCompleto(req.getTerapeutaNombre());
            if (!matches.isEmpty()) {
                terapeuta = matches.get(0);
                exigirTerapeutaActivo(terapeuta);
            } else {
                throw new IllegalArgumentException("Terapeuta no encontrado: '" + req.getTerapeutaNombre() + "'");
            }
        } else {
            throw new IllegalArgumentException("Se requiere terapeutaNombre");
        }

        TipoTerapia tipoTerapia = null;
        if (req.getTipoKey() != null) {
            tipoTerapia = tipoTerapiaRepository.findByKey(req.getTipoKey()).orElse(null);
        }

        CatEstadoCita estadoCita = null;
        if (req.getEstadoKey() != null) {
            estadoCita = catEstadoCitaRepository.findByKey(req.getEstadoKey()).orElse(null);
        }
        if (estadoCita == null) {
            estadoCita = catEstadoCitaRepository.findByKey("PROGRAMADA")
                    .orElseGet(() -> catEstadoCitaRepository.findAll().stream().findFirst().orElse(null));
        }

        CatModalidad modalidad = null;
        if (req.getModalidadKey() != null) {
            modalidad = catModalidadRepository.findByKey(req.getModalidadKey()).orElse(null);
        }
        if (modalidad == null) {
            modalidad = catModalidadRepository.findByKey("PRESENCIAL")
                    .orElseGet(() -> catModalidadRepository.findAll().stream().findFirst().orElse(null));
        }

        LocalDateTime fechaFin = (req.getFechaInicio() != null && req.getDuracionMinutos() != null)
                ? req.getFechaInicio().plusMinutes(req.getDuracionMinutos())
                : null;

        List<CitaDTO> resultado = new java.util.ArrayList<>();

        String tipoRecurrencia = req.getTipoRecurrencia() != null ? req.getTipoRecurrencia() : "EVENTUAL";

        Paciente p1 = buscarOCrearPaciente(req.getPaciente());
        if (p1 != null) {
            resultado.add(crearCitaParaPaciente(p1, terapeuta, tipoTerapia, estadoCita, modalidad,
                    req.getFechaInicio(), fechaFin, req.getDuracionMinutos(), req.getObservacion(),
                    req.getPrecioPorSesion(), req.getTratamientoId(), tipoRecurrencia,
                    req.getLoteMasivoId(), req.getTotalSesionesPlan(), req.getCuentaCreditoId()));
        }

        // Acompañantes: paciente2 (compatibilidad) mas la lista, que es lo que usa el front
        // para los tipos con cupo mayor a dos. Cada uno genera su propia cita en el mismo
        // horario; validarDisponibilidad se encarga de no pasarse del maxPacientes del tipo.
        List<PacienteInput> acompanantes = new java.util.ArrayList<>();
        if (req.getPaciente2() != null) acompanantes.add(req.getPaciente2());
        if (req.getPacientesAdicionales() != null) acompanantes.addAll(req.getPacientesAdicionales());

        for (PacienteInput input : acompanantes) {
            if (input == null) continue;
            Paciente acompanante = buscarOCrearPaciente(input);
            if (acompanante == null) continue;

            // Cada acompañante puede traer su propio tipo de terapia: compartir horario y
            // terapeuta no obliga a recibir lo mismo — en física uno puede venir a descarga
            // muscular y el otro a convencional. Sin esto el segundo heredaba el tipo del
            // primero aunque en pantalla se eligiera otro.
            TipoTerapia tipoDelAcompanante = tipoTerapia;
            if (input.getTipoKey() != null && !input.getTipoKey().isBlank()
                    && !input.getTipoKey().equals(req.getTipoKey())) {
                tipoDelAcompanante = tipoTerapiaRepository.findByKey(input.getTipoKey())
                        .orElseThrow(() -> new IllegalArgumentException(
                                "Tipo de terapia no encontrado: " + input.getTipoKey()));
            }

            // Duración, hora de fin y precio son los de la cita principal, aunque el tipo elegido
            // tenga otros en el catálogo: es el MISMO bloque con el mismo terapeuta, así que
            // termina cuando termina el bloque y se cobra lo que se acordó para él. Lo único que
            // cambia entre los pacientes del bloque es la terapia que queda registrada.
            resultado.add(crearCitaParaPaciente(acompanante, terapeuta, tipoDelAcompanante, estadoCita, modalidad,
                    req.getFechaInicio(), fechaFin, req.getDuracionMinutos(), req.getObservacion(),
                    req.getPrecioPorSesion(), null, tipoRecurrencia, null, null,
                    // El acompanante NO hereda el credito del paciente principal.
                    //
                    // Compartir el bloque no lo hace de la misma familia: es otra persona, con
                    // otro responsable, y colgarle la deuda a la cuenta del primero porque
                    // coincidieron en el horario seria cobrarle a quien no pidio nada. Si tambien
                    // va a credito, se le carga desde su propia cita.
                    null));
        }

        return resultado;
    }

    private CitaDTO crearCitaParaPaciente(Paciente paciente, Terapeuta terapeuta,
                                           TipoTerapia tipoTerapia, CatEstadoCita estadoCita,
                                           CatModalidad modalidad, LocalDateTime fechaInicio,
                                           LocalDateTime fechaFin, Integer duracionMinutos,
                                           String observacion,
                                           BigDecimal precioPorSesion,
                                           Long tratamientoIdExplicito,
                                           String tipoRecurrencia,
                                           String loteMasivoId,
                                           Integer loteTotalPlaneado,
                                           Long cuentaCreditoId) {
        validarDisponibilidad(terapeuta, fechaInicio, fechaFin,
                tipoTerapia != null ? tipoTerapia.getMaxPacientes() : null, null);
        validarPacienteDisponible(paciente, fechaInicio, fechaFin, null);

        if (loteMasivoId != null) {
            validarCupoLote(loteMasivoId, loteTotalPlaneado);
        }

        Tratamiento tratamiento = null;
        Sesion sesion = null;
        int siguienteNumero = 0;

        if (tratamientoIdExplicito != null) {
            // Paquete existente elegido explícitamente: se usa tal cual, sin crear nada nuevo.
            tratamiento = tratamientoRepository.findById(tratamientoIdExplicito)
                    .orElseThrow(() -> new IllegalArgumentException("Tratamiento no encontrado: " + tratamientoIdExplicito));
            if (tratamiento.getPaciente() == null || !tratamiento.getPaciente().getId().equals(paciente.getId())) {
                throw new IllegalArgumentException("El tratamiento seleccionado no pertenece a este paciente");
            }
            sesion = obtenerOCrearSesionDisponible(tratamiento);
            siguienteNumero = sesion.getNumero();
        }
        // Sin paquete: cada cita es normal e independiente — NO se crea ningún tratamiento.
        // Al atenderse, esta cita se registra como AtencionClinica, no como Sesion de un paquete.

        BigDecimal precio = precioPorSesion != null ? precioPorSesion
                : (tratamiento != null ? tratamiento.getPrecioPorSesion() : null);

        Cita cita = new Cita();
        cita.setPaciente(paciente);
        cita.setTipoTerapia(tipoTerapia);
        cita.setPrecio(precio);
        cita.setSesion(sesion);
        cita.setTerapeuta(terapeuta);
        cita.setModalidad(modalidad);
        cita.setEstado(estadoCita);
        cita.setEstadoPago(tratamiento != null
                ? estadoPagoAutomatico(tratamiento, siguienteNumero)
                : catEstadoPagoCitaRepository.findByKey("SIN_PAGO").orElse(null));
        cita.setFechaInicio(fechaInicio);
        cita.setFechaFin(fechaFin);
        cita.setDuracionMinutos(duracionMinutos);
        if (observacion != null) cita.setNotasPrevias(observacion);
        cita.setTipoRecurrencia(tipoRecurrencia != null ? tipoRecurrencia : "EVENTUAL");
        cita.setLoteMasivoId(loteMasivoId);
        cita.setLoteTotalPlaneado(loteTotalPlaneado);

        // A credito. En un lote masivo esto corre por cada cita del lote, asi que las N quedan
        // a cargo de la misma cuenta — que es como se pidio: se fia el bloque entero, no una.
        cuentaCreditoService.aplicarACita(cita, cuentaCreditoId);

        cita = citaRepository.save(cita);

        if (sesion != null) {
            sesion.setCitaActiva(cita);
            sesionRepository.save(sesion);
            // Igual que en createRapida: la sesion recien ocupada puede caer antes que otras ya
            // agendadas. Ver SesionRepository#renumerarPorFechaDeCita.
            sesionRepository.renumerarPorFechaDeCita(tratamiento.getId());
            // Y que el dinero ya cobrado del paquete llegue a esta sesion. Una sesion que nace
            // despues de que el paquete ya cobro se queda en cero y nadie vuelve a repartir:
            // la cita sale SIN_PAGO aunque el paciente no deba nada, y encima queda imposible
            // de cobrar. Ver RepartoPaqueteService.
            repartoPaquete.reconciliar(tratamiento.getId());
        }

        return toDTO(cita);
    }

    /**
     * Valida que [inicio, fin) esté dentro del horario del terapeuta (y no bloqueado por
     * una excepción) y que no supere el cupo simultáneo (maxPacientes) del tipo de terapia.
     * Lanza IllegalArgumentException (→ 400) si no cumple.
     */
    /**
     * Cuantos dias hacia atras se permite cargar una cita. 1 = ayer entero sigue abierto, para
     * registrar la atencion que quedo sin agendar el dia anterior.
     */
    private static final int DIAS_ATRASO_PERMITIDOS = 1;

    /** Se puede cargar una cita con hasta DIAS_ATRASO_PERMITIDOS dias de atraso, no mas. */
    private void validarFechaNoPasada(LocalDateTime fechaInicio) {
        if (fechaInicio == null) return;
        LocalDateTime minimo = LocalDate.now().minusDays(DIAS_ATRASO_PERMITIDOS).atStartOfDay();
        if (fechaInicio.isBefore(minimo)) {
            throw new IllegalArgumentException(
                    "No se puede crear una cita con mas de " + DIAS_ATRASO_PERMITIDOS
                    + " dia(s) de atraso (lo mas antiguo permitido es " + minimo.toLocalDate() + ").");
        }
    }

    private void validarDisponibilidad(Terapeuta terapeuta, LocalDateTime inicio, LocalDateTime fin,
                                        Integer maxPacientes, Long excluirCitaId) {
        validarDentroDeJornada(terapeuta, inicio, fin);
        validarCupo(terapeuta, inicio, fin, maxPacientes, excluirCitaId);
    }

    /**
     * La hora cae dentro del horario habitual del terapeuta y no choca con una excepción.
     *
     * Se exige al CREAR, que es donde evita agendar a quien ese día no está. Al EDITAR no: una
     * cita ya existe, y la jornada del terapeuta cambia con el tiempo — recepción tenía que
     * anular y rehacer una cita entera para moverla media hora, o para corregir un dato que ni
     * tocaba el horario, porque el bloque de aquel día ya no existe hoy. Mover una cita a una
     * hora que el terapeuta acepta puntualmente es una decisión de la clínica, no un dato
     * inválido. El cupo y el solapamiento del paciente sí se siguen exigiendo siempre.
     */
    private void validarDentroDeJornada(Terapeuta terapeuta, LocalDateTime inicio, LocalDateTime fin) {
        if (terapeuta == null || terapeuta.getId() == null || inicio == null || fin == null) return;
        if (!disponibilidadService.estaDentroDeHorario(terapeuta.getId(), inicio, fin)) {
            throw new IllegalArgumentException(
                    "El terapeuta no atiende en ese horario (fuera de su horario habitual o bloqueado por una excepción).");
        }
    }

    /**
     * Lo que una cita tenga cobrado por encima de su precio vuelve al saldo a favor del paciente.
     *
     * Bajarle el precio a una cita ya cobrada dejaba el dinero atrapado: la cita seguia figurando
     * con 30 cobrados aunque valiera 25, y esos 5 no estaban en el saldo del paciente ni en
     * ninguna otra parte. No se podian usar en la siguiente cita ni devolver, y el unico sitio
     * donde se veian era restando precio y pagado a mano.
     *
     * No es un caso raro, porque cobrar es lo que le PONE precio a muchas citas: la mayoria de
     * tipos de terapia no tiene precio recomendado cargado y recepcion no puede fijarlo al crear,
     * asi que el importe cobrado pasa a ser el precio de la cita. En cuanto alguien escribe
     * despues el precio de verdad y es menor, aparece el excedente. En produccion le habia pasado
     * a 8 citas por S/ 89 antes de esto.
     *
     * Si la cita es de un paquete, el excedente se le descuenta tambien al paquete: su
     * total_cobrado respalda lo que muestran sus citas, y dejarlo arriba haria que la
     * reconciliacion ({@link RepartoPaqueteService}) volviera a posar ese dinero sobre la cita en
     * el siguiente cobro, deshaciendo la devolucion.
     */
    private void devolverExcedenteDePrecio(Cita cita, BigDecimal precioNuevo) {
        if (cita == null || precioNuevo == null || precioNuevo.compareTo(BigDecimal.ZERO) <= 0) return;
        BigDecimal pagado = cita.getMontoPagado() != null ? cita.getMontoPagado() : BigDecimal.ZERO;
        final BigDecimal exceso = pagado.subtract(precioNuevo);
        if (exceso.compareTo(BigDecimal.ZERO) <= 0) return;

        cita.setMontoPagado(precioNuevo);

        Tratamiento paquete = cita.getSesion() != null ? cita.getSesion().getTratamiento() : null;
        final Long paqueteId = paquete != null ? paquete.getId() : null;
        if (paqueteId != null) {
            tratamientoRepository.findById(paqueteId).ifPresent(p -> {
                BigDecimal cobrado = p.getTotalCobrado() != null ? p.getTotalCobrado() : BigDecimal.ZERO;
                p.setTotalCobrado(cobrado.subtract(exceso).max(BigDecimal.ZERO));
                tratamientoRepository.save(p);
            });
        }

        // Los pagos de la cita dejan de atribuirle ese dinero y lo declaran saldo generado.
        //
        // No es cosmetico: CuadreService compara monto_pagado de la cita contra la suma de
        // monto_aplicado de sus pagos y OFRECE CORREGIRLO escribiendo la suma en la cita. Si los
        // pagos se quedaran diciendo 30, el primer "corregir" del reconciliador devolveria la
        // cita a 30 — y el paciente se quedaria con los 5 a favor Y los 5 encima de la cita.
        // Dinero inventado por arreglar dinero perdido.
        //
        // Esto se escribio aqui primero, cuando parecia un caso suelto; resultó ser la unica
        // de las cinco formas de retirar dinero que lo hacia. Ahora es de todas:
        // PagoService.retirarDeLoAplicado.
        List<Pago> pagosDeLaCita = new ArrayList<>(pagoRepository.findByCitaId(cita.getId()));
        Long pagoTocado = pagosDeLaCita.stream()
                .filter(pg -> !Boolean.TRUE.equals(pg.getEsDevolucion()) && !Boolean.TRUE.equals(pg.getEsAdicional()))
                .filter(pg -> pg.getMontoAplicado() != null && pg.getMontoAplicado().compareTo(BigDecimal.ZERO) > 0)
                .map(Pago::getId).max(java.util.Comparator.naturalOrder()).orElse(null);
        BigDecimal conRespaldo = pagoService.retirarDeLoAplicado(pagosDeLaCita, exceso, true);

        String motivo = "Se le bajo el precio a " + describirCita(cita) + " — los S/ "
                + exceso.setScale(2, RoundingMode.HALF_UP) + " cobrados de mas quedan a favor";
        // Sin respaldo no se crea credito de la nada: el mismo criterio que al anular una cita
        // que se "cobro" sin que entrara dinero.
        if (conRespaldo.compareTo(BigDecimal.ZERO) > 0) {
            sumarSaldoAFavor(cita.getPaciente(), conRespaldo, motivo, cita);
        }
        // Y el libro lo cuenta como lo cuenta todo: con un asiento nuevo que retira la deuda
        // que ese dinero cubria y la pone como credito del paciente. Cuadra por construccion.
        libro.anulacionAFavor(cita.getPaciente() != null ? cita.getPaciente().getId() : null,
                pagoTocado, exceso, conRespaldo, cita.getId(), paqueteId, motivo);
    }

    /** Como se nombra una cita en el historial del saldo: el tipo de terapia y su fecha. */
    private String describirCita(Cita cita) {
        String tipo = cita.getTipoTerapia() != null && cita.getTipoTerapia().getNombre() != null
                ? cita.getTipoTerapia().getNombre() : "la cita";
        String cuando = cita.getFechaInicio() != null
                ? cita.getFechaInicio().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))
                : "";
        return tipo + (cuando.isEmpty() ? "" : " del " + cuando);
    }

    /**
     * El estado de pago que le toca a una cita por lo que debe y lo que lleva pagado.
     *
     * Es derivado, no se elige: cambiar el precio sin recalcularlo dejaba citas mintiendo —subir
     * el precio de una cita ya cobrada la mantenia en PAGADA aunque quedara saldo, y la deuda
     * desaparecia de la vista. DESCONTADA no sale de aqui: no se deriva del dinero sino del
     * hecho de que el paciente no vino, y lo pone la inasistencia.
     */
    /**
     * Vuelve a deducir el estado de pago de la cita de su precio y de lo que lleva cobrado.
     *
     * Lo necesita quien deshace una inasistencia: la cita se queda con el dinero encima pero ya
     * no es una penalidad, asi que DESCONTADA deja de tener sentido. La edicion de citas ya
     * hacia esto al sacar una cita de NO_ASISTIO a mano; borrar la atencion no, y la cita
     * quedaba "Programada / Descontada", que no es ningun estado real.
     */
    @Transactional
    public void recalcularEstadoPago(Cita cita) {
        aplicarEstadoPagoDerivado(cita, cita.getPrecio());
        citaRepository.save(cita);
    }

    private void aplicarEstadoPagoDerivado(Cita cita, BigDecimal precio) {
        BigDecimal debe   = precio != null ? precio : BigDecimal.ZERO;
        BigDecimal pagado = cita.getMontoPagado() != null ? cita.getMontoPagado() : BigDecimal.ZERO;
        String key;
        if (pagado.compareTo(BigDecimal.ZERO) <= 0) {
            // Sin nada pagado, una cita a credito NO es "Sin pago": se debe a proposito y se sabe
            // a quien cobrarselo. Si se derivara a SIN_PAGO, corregirle el precio a una cita a
            // credito le borraria la marca y volveria a mezclarse con las 642 que no son deuda.
            key = cita.getCuentaCredito() != null ? "A_CREDITO" : "SIN_PAGO";
        }
        else if (pagado.compareTo(debe) >= 0)       key = "PAGADA";
        else                                        key = "PARCIAL";
        catEstadoPagoCitaRepository.findByKey(key).ifPresent(cita::setEstadoPago);
    }

    /** No se puede meter a más pacientes de los que admite el tipo de terapia en ese bloque. */
    private void validarCupo(Terapeuta terapeuta, LocalDateTime inicio, LocalDateTime fin,
                             Integer maxPacientes, Long excluirCitaId) {
        if (terapeuta == null || terapeuta.getId() == null || inicio == null || fin == null) return;

        int capacidad = (maxPacientes != null && maxPacientes > 0) ? maxPacientes : 1;
        List<Cita> solapadas = excluirCitaId != null
                ? citaRepository.findByTerapeutaIdAndFechaInicioLessThanAndFechaFinGreaterThanAndEstado_KeyNotInAndIdNotAndEliminadoFalse(
                        terapeuta.getId(), fin, inicio, ESTADOS_QUE_NO_OCUPAN, excluirCitaId)
                : citaRepository.findByTerapeutaIdAndFechaInicioLessThanAndFechaFinGreaterThanAndEstado_KeyNotInAndEliminadoFalse(
                        terapeuta.getId(), fin, inicio, ESTADOS_QUE_NO_OCUPAN);
        if (solapadas.size() >= capacidad) {
            throw new IllegalArgumentException("El terapeuta ya tiene el cupo completo en ese horario.");
        }
    }

    /**
     * Un paciente no puede tener dos citas activas que se solapen en el tiempo — no puede estar
     * en dos sesiones a la vez, sin importar si son con el mismo terapeuta o con otro distinto.
     */
    private void validarPacienteDisponible(Paciente paciente, LocalDateTime inicio, LocalDateTime fin, Long excluirCitaId) {
        if (paciente == null || paciente.getId() == null || inicio == null || fin == null) return;

        List<Cita> solapadas = excluirCitaId != null
                ? citaRepository.findByPacienteIdAndFechaInicioLessThanAndFechaFinGreaterThanAndEstado_KeyNotInAndIdNotAndEliminadoFalse(
                        paciente.getId(), fin, inicio, ESTADOS_QUE_NO_OCUPAN, excluirCitaId)
                : citaRepository.findByPacienteIdAndFechaInicioLessThanAndFechaFinGreaterThanAndEstado_KeyNotInAndEliminadoFalse(
                        paciente.getId(), fin, inicio, ESTADOS_QUE_NO_OCUPAN);
        if (!solapadas.isEmpty()) {
            throw new IllegalArgumentException(
                    "El paciente ya tiene otra cita en ese horario — no puede estar en dos sesiones a la vez. "
                            + "Choca con " + describirParaElChoque(solapadas.get(0)) + ".");
        }
    }

    /**
     * Como se nombra la cita que esta ocupando el hueco.
     *
     * Decir solo «ya tiene otra cita» obliga a ir a buscarla, y al crear un paquete el aviso se
     * daba en bloque —«se crearon 2 de 5, las demas tenian conflicto»— sin decir cual de las
     * cinco ni contra que. Con el numero, la terapia y la hora se resuelve en el momento: casi
     * siempre es una cita suelta vieja, de otro tipo de terapia, que nadie recordaba.
     */
    private static String describirParaElChoque(Cita c) {
        StringBuilder sb = new StringBuilder("la cita #").append(c.getId());
        String tipo = c.getTipoTerapia() != null ? c.getTipoTerapia().getNombre() : null;
        if (tipo != null && !tipo.isBlank()) sb.append(" (").append(tipo).append(")");
        if (c.getFechaInicio() != null) {
            sb.append(" del ").append(c.getFechaInicio()
                    .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")));
        }
        return sb.toString();
    }

    public CitaDTO toDTO(Cita c) {
        CitaDTO dto = new CitaDTO();
        dto.setId(c.getId());
        dto.setFechaInicio(c.getFechaInicio());
        dto.setFechaFin(c.getFechaFin());
        dto.setDuracionMinutos(c.getDuracionMinutos());
        dto.setLinkVideollamada(c.getLinkVideollamada());
        dto.setNotasPrevias(c.getNotasPrevias());
        dto.setRecordatorioEnviado(c.getRecordatorioEnviado());
        dto.setTipoRecurrencia(c.getTipoRecurrencia());
        // La marca de asistencia, para las respuestas que salen de la entidad (crear, editar,
        // marcar). En los listados la rellena la proyeccion, que arma el DTO sin pasar por aqui.
        dto.setMarca(c.getMarca());
        dto.setMarcaPorNombre(c.getMarcaPor() != null
                ? (c.getMarcaPor().getNombre() + " " + c.getMarcaPor().getApellido()).trim() : null);
        dto.setMarcaEn(c.getMarcaEn());
        dto.setMotivoEstado(c.getMotivoEstado());
        if (c.getReprogramacionDe() != null) dto.setReprogramacionDe(c.getReprogramacionDe().getId());
        dto.setPrecio(c.getPrecio());
        dto.setMontoPagado(c.getMontoPagado());
        dto.setLoteMasivoId(c.getLoteMasivoId());

        if (c.getEstado() != null) {
            dto.setEstado(c.getEstado().getKey());
            dto.setEstadoNombre(c.getEstado().getNombre());
            dto.setEstadoColor(c.getEstado().getColorHex());
        }

        if (c.getEstadoPago() != null) {
            dto.setEstadoPagoKey(c.getEstadoPago().getKey());
            dto.setEstadoPagoNombre(c.getEstadoPago().getNombre());
            dto.setEstadoPagoColor(c.getEstadoPago().getColor());
        }

        if (c.getModalidad() != null) {
            dto.setModalidad(c.getModalidad().getKey());
        }

        if (c.getTerapeuta() != null && c.getTerapeuta().getUsuario() != null) {
            Usuario u = c.getTerapeuta().getUsuario();
            dto.setTerapeutaNombre(u.getNombre() + " " + u.getApellido());
            dto.setTerapeutaId(c.getTerapeuta().getId());
        }

        // Paciente y tipo de terapia son directos de la cita — ya no dependen de un paquete.
        if (c.getPaciente() != null) {
            Paciente p = c.getPaciente();
            dto.setPacienteId(p.getId());
            dto.setPacienteNombre(p.getNombre());
            dto.setPacienteApellido(p.getApellido());
            dto.setPacienteDni(p.getDni());
            dto.setPacienteTelefono(p.getTelefono());
            dto.setPacienteCorreo(p.getCorreo());
        }

        if (c.getTipoTerapia() != null) {
            dto.setTipoTerapiaKey(c.getTipoTerapia().getKey());
            dto.setTipoTerapiaNombre(c.getTipoTerapia().getNombre());
        }

        // Sesión: solo existe si esta cita está ligada a un paquete.
        Sesion s = c.getSesion();
        if (s != null) {
            dto.setSesionId(s.getId());
            dto.setNumeroSesion(s.getNumero());

            Tratamiento t = s.getTratamiento();
            if (t != null) {
                dto.setTotalSesiones(t.getTotalSesiones());
                dto.setObservacion(t.getNotas());
                dto.setTratamientoId(t.getId());
                dto.setTratamientoNombre(t.getNombre());
            }
        }

        return dto;
    }
}
