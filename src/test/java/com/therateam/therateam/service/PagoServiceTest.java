package com.therateam.therateam.service;

import com.therateam.therateam.model.CatEstadoPagoCita;
import com.therateam.therateam.model.Cita;
import com.therateam.therateam.model.Paciente;
import com.therateam.therateam.model.Pago;
import com.therateam.therateam.model.Sesion;
import com.therateam.therateam.model.Tratamiento;
import com.therateam.therateam.repository.CatEstadoPagoCitaRepository;
import com.therateam.therateam.repository.CatMetodoPagoRepository;
import com.therateam.therateam.repository.CitaRepository;
import com.therateam.therateam.repository.PacienteRepository;
import com.therateam.therateam.repository.PagoRepository;
import com.therateam.therateam.repository.SaldoMovimientoRepository;
import com.therateam.therateam.repository.SesionRepository;
import com.therateam.therateam.repository.TratamientoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Cubre el cálculo de saldo a favor / monto aplicado en PagoService.save() — es dinero real,
 * así que un error de redondeo o de signo aquí se traduce directo en una cuenta mal cobrada.
 * El saldo a favor vive en el PACIENTE (no en el paquete): cada test arma un Paciente con su
 * saldo previo y verifica que el saldo final quede ahí, sin importar si el pago fue contra un
 * paquete, una cita suelta, o ninguno de los dos ("adelanto general").
 */
@ExtendWith(MockitoExtension.class)
class PagoServiceTest {

    @Mock private PagoRepository repository;
    @Mock private CitaRepository citaRepository;
    @Mock private CatEstadoPagoCitaRepository catEstadoPagoCitaRepository;
    @Mock private TratamientoRepository tratamientoRepository;
    @Mock private SesionRepository sesionRepository;
    @Mock private PacienteRepository pacienteRepository;
    @Mock private CatMetodoPagoRepository catMetodoPagoRepository;
    @Mock private SaldoMovimientoService saldoMovimientoService;
    @Mock private SaldoMovimientoRepository saldoMovimientoRepository;
    @Mock private VentaService ventaService;
    @Mock private com.therateam.therateam.repository.CierreCajaRepository cierreCajaRepository;
    @Mock private CajaService cajaService;
    /**
     * El libro de movimientos va mockeado: estos tests miran lo que el motor CALCULA, y el libro
     * solo anota lo ya decidido. Que sus asientos cuadren se comprueba en otro sitio —la propia
     * base lo exige, y la batería db/pruebas-dinero.sh lo recorre de punta a punta.
     */
    @Mock private LibroService libro;

    /**
     * El reparto entre las sesiones del paquete vive en su propio bean desde que hubo que poder
     * confirmarlo aunque el cobro se rechace. Va mockeado igual que el libro: estos tests miran
     * cuanto decide aplicar el motor, no en que cita acaba posado cada sol.
     */
    @Mock private RepartoPaqueteService repartoPaquete;
    @Mock private jakarta.persistence.EntityManager em;

    private PagoService service;

    @BeforeEach
    void setUp() {
        service = new PagoService(repository, citaRepository, catEstadoPagoCitaRepository,
                tratamientoRepository, libro, sesionRepository, pacienteRepository,
                catMetodoPagoRepository, saldoMovimientoService, saldoMovimientoRepository,
                ventaService, cierreCajaRepository, cajaService, repartoPaquete, em);
        lenient().when(ventaService.preparar(any())).thenReturn(java.util.List.of());
        // Por defecto la caja del dia esta abierta; el test del bloqueo lo cambia a proposito.
        lenient().when(cierreCajaRepository.findByFechaAndTurno(any(), any())).thenReturn(Optional.empty());
        lenient().when(cajaService.horaCorte()).thenReturn(java.time.LocalTime.of(13, 0));
        lenient().when(repository.save(any(Pago.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(pacienteRepository.save(any(Paciente.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private Paciente paciente(BigDecimal saldoAFavor) {
        Paciente p = new Paciente();
        p.setId(1L);
        p.setSaldoAFavor(saldoAFavor);
        return p;
    }

    private Tratamiento tratamiento(BigDecimal precioPorSesion, int totalSesiones, BigDecimal totalCobrado) {
        Tratamiento t = new Tratamiento();
        t.setId(1L);
        t.setPrecioPorSesion(precioPorSesion);
        t.setTotalSesiones(totalSesiones);
        t.setTotalCobrado(totalCobrado);
        return t;
    }

    /** Todo pago requiere paciente (campo obligatorio de Pago) — este helper deja el mock listo. */
    private Paciente stubPaciente(BigDecimal saldoAFavor) {
        Paciente p = paciente(saldoAFavor);
        when(pacienteRepository.findById(1L)).thenReturn(Optional.of(p));
        return p;
    }

    private Pago pagoParaTratamiento(Long tratamientoId, BigDecimal montoRecibido) {
        Pago p = new Pago();
        Tratamiento ref = new Tratamiento();
        ref.setId(tratamientoId);
        p.setTratamiento(ref);
        Paciente pacRef = new Paciente();
        pacRef.setId(1L);
        p.setPaciente(pacRef);
        p.setMontoRecibido(montoRecibido);
        return p;
    }

    @Test
    void save_pagoParcialDePaquete_aplicaTodoYNoGeneraSaldo() {
        // Paquete de 10 sesiones a 50 c/u = 500 total, nada cobrado aún. Paciente sin saldo previo.
        Tratamiento t = tratamiento(new BigDecimal("50"), 10, BigDecimal.ZERO);
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        Paciente paciente = stubPaciente(BigDecimal.ZERO);

        Pago pago = pagoParaTratamiento(1L, new BigDecimal("200"));
        Pago resultado = service.save(pago);

        assertThat(resultado.getMontoAplicado()).isEqualByComparingTo("200");
        assertThat(resultado.getSaldoGenerado()).isEqualByComparingTo("0");
        assertThat(t.getTotalCobrado()).isEqualByComparingTo("200");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("0");
    }

    @Test
    void save_pagoQueSuperaLaDeuda_generaSaldoAFavor() {
        // Deuda pendiente = 500 - 450 = 50, pero se paga 100 -> 50 aplicado, 50 de saldo a favor del paciente.
        Tratamiento t = tratamiento(new BigDecimal("50"), 10, new BigDecimal("450"));
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        Paciente paciente = stubPaciente(BigDecimal.ZERO);

        Pago pago = pagoParaTratamiento(1L, new BigDecimal("100"));
        Pago resultado = service.save(pago);

        assertThat(resultado.getMontoAplicado()).isEqualByComparingTo("50");
        assertThat(resultado.getSaldoGenerado()).isEqualByComparingTo("50");
        assertThat(t.getTotalCobrado()).isEqualByComparingTo("500");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("50");
    }

    @Test
    void save_usaElSaldoAFavorArrastradoAntesQueElNuevoPago() {
        // El paciente ya tenía 30 de saldo a favor (de cualquier paquete/cita anterior); paga 20
        // más -> disponible 50, deuda pendiente 500-480=20.
        Tratamiento t = tratamiento(new BigDecimal("50"), 10, new BigDecimal("480"));
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        Paciente paciente = stubPaciente(new BigDecimal("30"));

        Pago pago = pagoParaTratamiento(1L, new BigDecimal("20"));
        Pago resultado = service.save(pago);

        assertThat(resultado.getSaldoPrevio()).isEqualByComparingTo("30");
        assertThat(resultado.getMontoAplicado()).isEqualByComparingTo("20");
        assertThat(resultado.getSaldoGenerado()).isEqualByComparingTo("30");
        assertThat(t.getTotalCobrado()).isEqualByComparingTo("500");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("30");
    }

    @Test
    void save_adelantoDeCitaSuelta_quedaParcialSiNoCubreElPrecio() {
        Cita cita = new Cita();
        cita.setId(5L);
        cita.setPrecio(new BigDecimal("100"));
        cita.setMontoPagado(BigDecimal.ZERO);
        when(citaRepository.findById(5L)).thenReturn(Optional.of(cita));
        stubPaciente(BigDecimal.ZERO);
        CatEstadoPagoCita parcial = new CatEstadoPagoCita();
        parcial.setKey("PARCIAL");
        when(catEstadoPagoCitaRepository.findByKey("PARCIAL")).thenReturn(Optional.of(parcial));

        Pago pago = new Pago();
        Cita ref = new Cita();
        ref.setId(5L);
        pago.setCita(ref);
        Paciente pacRef = new Paciente(); pacRef.setId(1L);
        pago.setPaciente(pacRef);
        pago.setMontoRecibido(new BigDecimal("40"));

        Pago resultado = service.save(pago);

        assertThat(resultado.getMontoAplicado()).isEqualByComparingTo("40");
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("40");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PARCIAL");
    }

    /** Ni paquete ni cita con precio propio: todo el dinero queda como saldo a favor del paciente. */
    @Test
    void save_adelantoGeneralSinCitaNiPaquete_todoQuedaComoSaldoAFavor() {
        Paciente paciente = stubPaciente(new BigDecimal("10"));

        Pago pago = new Pago();
        Paciente pacRef = new Paciente(); pacRef.setId(1L);
        pago.setPaciente(pacRef);
        pago.setMontoRecibido(new BigDecimal("15"));

        Pago resultado = service.save(pago);

        assertThat(resultado.getMontoAplicado()).isEqualByComparingTo("0");
        assertThat(resultado.getSaldoGenerado()).isEqualByComparingTo("25");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("25");
    }

    /** montoRecibido=0 es válido: cubre la deuda solo con el saldo a favor, sin dinero nuevo. */
    @Test
    void save_soloConSaldoAFavorSinDineroNuevo_puedeDejarLaCitaParcial() {
        Cita cita = new Cita();
        cita.setId(9L);
        cita.setPrecio(new BigDecimal("60"));
        cita.setMontoPagado(BigDecimal.ZERO);
        when(citaRepository.findById(9L)).thenReturn(Optional.of(cita));
        Paciente paciente = stubPaciente(new BigDecimal("20"));
        CatEstadoPagoCita parcial = new CatEstadoPagoCita();
        parcial.setKey("PARCIAL");
        when(catEstadoPagoCitaRepository.findByKey("PARCIAL")).thenReturn(Optional.of(parcial));

        Pago pago = new Pago();
        Cita ref = new Cita(); ref.setId(9L);
        pago.setCita(ref);
        Paciente pacRef = new Paciente(); pacRef.setId(1L);
        pago.setPaciente(pacRef);
        pago.setMontoRecibido(BigDecimal.ZERO);

        Pago resultado = service.save(pago);

        assertThat(resultado.getMontoAplicado()).isEqualByComparingTo("20");
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("20");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PARCIAL");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("0");
    }

    private Sesion sesionConCita(int numero, Long citaId, BigDecimal precio, BigDecimal montoPagado) {
        Cita c = new Cita();
        c.setId(citaId);
        c.setPrecio(precio);
        c.setMontoPagado(montoPagado);
        Sesion s = new Sesion();
        s.setNumero(numero);
        s.setCitaActiva(c);
        return s;
    }

    @Test
    void save_adelantoDePaqueteSinCitaEspecifica_mandaARepartirLoAplicado() {
        // Paquete de 5 sesiones a 57. Un adelanto de 100 se aplica entero (la deuda es 285) y se
        // manda a repartir entre las sesiones. Donde acaba posado cada sol lo prueba
        // RepartoPaqueteServiceTest; aqui importa que se delegue, y con cuanto.
        Tratamiento t = tratamiento(new BigDecimal("57"), 5, BigDecimal.ZERO);
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        stubPaciente(BigDecimal.ZERO);

        Pago pago = pagoParaTratamiento(1L, new BigDecimal("100"));
        service.save(pago);

        assertThat(pago.getMontoAplicado()).isEqualByComparingTo("100");
        verify(repartoPaquete).repartir(eq(1L), argThat(m -> m.compareTo(new BigDecimal("100")) == 0),
                argThat(m -> m.compareTo(new BigDecimal("57")) == 0));
    }

    @Test
    void save_pagoDirigidoAUnaCitaDelPaquete_completaLaQueYaEstabaParcial() {
        // La cita ya tenía 26 de 57 pagado (PARCIAL de un adelanto anterior); un pago de 31
        // dirigido a esa misma cita debe completarla a PAGADA sin volver a cobrar el precio entero.
        Tratamiento t = tratamiento(new BigDecimal("57"), 5, new BigDecimal("26"));
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        stubPaciente(BigDecimal.ZERO);

        Cita cita = new Cita();
        cita.setId(102L);
        cita.setPrecio(new BigDecimal("57"));
        cita.setMontoPagado(new BigDecimal("26"));
        when(citaRepository.findById(102L)).thenReturn(Optional.of(cita));

        CatEstadoPagoCita pagada = new CatEstadoPagoCita(); pagada.setKey("PAGADA");
        when(catEstadoPagoCitaRepository.findByKey("PAGADA")).thenReturn(Optional.of(pagada));

        Pago pago = pagoParaTratamiento(1L, new BigDecimal("31"));
        Cita citaRef = new Cita(); citaRef.setId(102L);
        pago.setCita(citaRef);

        service.save(pago);

        assertThat(cita.getMontoPagado()).isEqualByComparingTo("57");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PAGADA");
    }

    @Test
    void delete_revierteElTotalCobradoYNoTocaUnSaldoQueEstePagoNoMovio() {
        // El pago no genero ni consumio saldo (previo 0, generado 0): su efecto es 0, asi que el
        // saldo que el paciente tenga ahora viene de otro movimiento y debe quedarse como esta.
        // Antes se hacia setSaldoAFavor(saldoPrevio) y estos 50 desaparecian sin motivo.
        Tratamiento t = tratamiento(new BigDecimal("50"), 10, new BigDecimal("500"));
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        Paciente paciente = paciente(new BigDecimal("50"));
        when(pacienteRepository.findById(1L)).thenReturn(Optional.of(paciente));

        Pago pagoAEliminar = pagoParaTratamiento(1L, new BigDecimal("100"));
        pagoAEliminar.setId(7L);
        pagoAEliminar.setMontoAplicado(new BigDecimal("50"));
        pagoAEliminar.setSaldoPrevio(BigDecimal.ZERO);
        pagoAEliminar.setSaldoGenerado(BigDecimal.ZERO);
        when(repository.findById(7L)).thenReturn(Optional.of(pagoAEliminar));

        boolean eliminado = service.delete(7L, "prueba");

        assertThat(eliminado).isTrue();
        assertThat(t.getTotalCobrado()).isEqualByComparingTo("450");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("50");
    }

    @Test
    void delete_deUnAdelantoIntacto_bajaElSaldoExactamenteLoQueEsePagoDejo() {
        // Un adelanto de 200 sobre saldo 0, y despues entraron otros 100 por otra via. Borrarlo
        // tiene que dejar 100, no "restaurar" el 0 que habia el dia del adelanto.
        Paciente paciente = paciente(new BigDecimal("300"));
        when(pacienteRepository.findById(1L)).thenReturn(Optional.of(paciente));

        Pago adelanto = pagoParaTratamiento(null, new BigDecimal("200"));
        adelanto.setTratamiento(null);
        adelanto.setId(9L);
        adelanto.setMontoAplicado(BigDecimal.ZERO);
        adelanto.setSaldoPrevio(BigDecimal.ZERO);
        adelanto.setSaldoGenerado(new BigDecimal("200"));
        when(repository.findById(9L)).thenReturn(Optional.of(adelanto));

        assertThat(service.delete(9L, "prueba")).isTrue();
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("100");
    }

    @Test
    void delete_sinMotivo_seNiegaYNoLeeNiElPago() {
        // El motivo se exige antes de buscar el pago: si se pudiera borrar sin decir por que, el
        // historial del paciente quedaria con un movimiento de dinero sin explicacion, que es
        // exactamente el caso que lo pedia (saldo registrado por error en recepcion).
        for (String vacio : new String[] { null, "", "   " }) {
            assertThatThrownBy(() -> service.delete(7L, vacio))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("motivo");
        }
        verify(repository, never()).deleteById(any());
    }

    @Test
    void delete_seNiegaCuandoElSaldoDeEsePagoYaSeGasto() {
        // Dejo 200 a favor y solo quedan 20: deshacerlo dejaria el saldo en -180, dinero que la
        // clinica ya conto como cobrado. Se corta antes de tocar nada.
        Paciente paciente = paciente(new BigDecimal("20"));
        when(pacienteRepository.findById(1L)).thenReturn(Optional.of(paciente));

        Pago adelanto = pagoParaTratamiento(null, new BigDecimal("200"));
        adelanto.setTratamiento(null);
        adelanto.setId(11L);
        adelanto.setSaldoPrevio(BigDecimal.ZERO);
        adelanto.setSaldoGenerado(new BigDecimal("200"));
        when(repository.findById(11L)).thenReturn(Optional.of(adelanto));

        assertThatThrownBy(() -> service.delete(11L, "prueba"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("solo quedan");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("20");
    }

    @Test
    void delete_dePagoDePaquete_devuelveLasCitasDeSusSesionesASinPago() {
        // El reparto de save() llena las sesiones en orden; al eliminar el pago hay que deshacerlo
        // desde la última hacia atrás. Antes solo se bajaba totalCobrado y las citas se quedaban
        // marcadas como PAGADA sin ningún pago detrás.
        Tratamiento t = tratamiento(new BigDecimal("57"), 5, new BigDecimal("100"));
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        Paciente paciente = paciente(BigDecimal.ZERO);
        when(pacienteRepository.findById(1L)).thenReturn(Optional.of(paciente));

        // Estado tal como lo dejó el adelanto de 100: la 1ra completa, la 2da a medias.
        Sesion s1 = sesionConCita(1, 101L, new BigDecimal("57"), new BigDecimal("57"));
        Sesion s2 = sesionConCita(2, 102L, new BigDecimal("57"), new BigDecimal("43"));
        Sesion s3 = sesionConCita(3, 103L, new BigDecimal("57"), BigDecimal.ZERO);
        when(sesionRepository.findByTratamientoIdWithCita(1L)).thenReturn(List.of(s1, s2, s3));
        when(citaRepository.findById(101L)).thenReturn(Optional.of(s1.getCitaActiva()));
        when(citaRepository.findById(102L)).thenReturn(Optional.of(s2.getCitaActiva()));

        CatEstadoPagoCita sinPago = new CatEstadoPagoCita(); sinPago.setKey("SIN_PAGO");
        when(catEstadoPagoCitaRepository.findByKey("SIN_PAGO")).thenReturn(Optional.of(sinPago));

        Pago pagoAEliminar = pagoParaTratamiento(1L, new BigDecimal("100"));
        pagoAEliminar.setId(7L);
        pagoAEliminar.setMontoAplicado(new BigDecimal("100"));
        pagoAEliminar.setSaldoPrevio(BigDecimal.ZERO);
        when(repository.findById(7L)).thenReturn(Optional.of(pagoAEliminar));

        assertThat(service.delete(7L, "prueba")).isTrue();

        assertThat(t.getTotalCobrado()).isEqualByComparingTo("0");
        assertThat(s1.getCitaActiva().getMontoPagado()).isEqualByComparingTo("0");
        assertThat(s1.getCitaActiva().getEstadoPago().getKey()).isEqualTo("SIN_PAGO");
        assertThat(s2.getCitaActiva().getMontoPagado()).isEqualByComparingTo("0");
        assertThat(s2.getCitaActiva().getEstadoPago().getKey()).isEqualTo("SIN_PAGO");
        assertThat(s3.getCitaActiva().getMontoPagado()).isEqualByComparingTo("0");
    }

    @Test
    void delete_deCitaSinPrecio_tambienLaDevuelveASinPago() {
        // Una cita sin precio propio se marcaba PAGADA al cobrarla, pero al eliminar el pago la
        // reversión se saltaba ese caso y la cita seguía diciendo PAGADA para siempre.
        Cita cita = new Cita();
        cita.setId(55L);
        cita.setPrecio(BigDecimal.ZERO);
        cita.setMontoPagado(new BigDecimal("80"));
        when(citaRepository.findById(55L)).thenReturn(Optional.of(cita));
        Paciente paciente = paciente(BigDecimal.ZERO);
        when(pacienteRepository.findById(1L)).thenReturn(Optional.of(paciente));

        CatEstadoPagoCita sinPago = new CatEstadoPagoCita(); sinPago.setKey("SIN_PAGO");
        when(catEstadoPagoCitaRepository.findByKey("SIN_PAGO")).thenReturn(Optional.of(sinPago));

        Pago pagoAEliminar = new Pago();
        pagoAEliminar.setId(9L);
        Paciente pacRef = new Paciente(); pacRef.setId(1L);
        pagoAEliminar.setPaciente(pacRef);
        Cita citaRef = new Cita(); citaRef.setId(55L);
        pagoAEliminar.setCita(citaRef);
        pagoAEliminar.setMontoAplicado(new BigDecimal("80"));
        pagoAEliminar.setSaldoPrevio(BigDecimal.ZERO);
        when(repository.findById(9L)).thenReturn(Optional.of(pagoAEliminar));

        assertThat(service.delete(9L, "prueba")).isTrue();

        assertThat(cita.getMontoPagado()).isEqualByComparingTo("0");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("SIN_PAGO");
    }

    // ─────────── Retirar dinero deja el cobro diciendo lo que de verdad cubre ───────────
    //
    // monto_aplicado es cuanto de un pago SIGUE cubriendo deuda. Mientras no lo fuera, cada
    // devolucion dejaba el paquete por debajo de la suma de sus pagos y CuadreService marcaba
    // el paquete como descuadrado, ofreciendo «corregirlo» hacia arriba — es decir, cobrarle
    // otra vez al paciente lo que ya le habian devuelto. 28 paquetes y S/ 4.118 en produccion.
    //
    // delete() nunca tuvo el problema, pero de rebote: borra la fila, asi que la suma baja sola.

    @Test
    void revertirComoSaldoAFavor_dejaElCobroDiciendoLoQueDeVerdadCubre() {
        Tratamiento t = tratamiento(new BigDecimal("50"), 10, new BigDecimal("500"));
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        Paciente paciente = paciente(BigDecimal.ZERO);
        when(pacienteRepository.findById(1L)).thenReturn(Optional.of(paciente));

        Pago cobro = pagoParaTratamiento(1L, new BigDecimal("100"));
        cobro.setId(7L);
        cobro.setTrajoDinero(true);
        cobro.setMontoAplicado(new BigDecimal("100"));
        cobro.setSaldoPrevio(BigDecimal.ZERO);
        cobro.setSaldoGenerado(BigDecimal.ZERO);
        when(repository.findById(7L)).thenReturn(Optional.of(cobro));

        service.revertirComoSaldoAFavor(7L, "Anulaci\u00f3n de cita");

        assertThat(t.getTotalCobrado()).isEqualByComparingTo("400");
        // La mitad que faltaba: el cobro deja de decir que aplica esos 100.
        assertThat(cobro.getMontoAplicado()).isEqualByComparingTo("0");
        // El dinero se queda a favor del paciente, y el cobro lo declara.
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("100");
        assertThat(cobro.getSaldoGenerado()).isEqualByComparingTo("100");
        // Lo que entro por caja ese dia no se reescribe.
        assertThat(cobro.getMontoRecibido()).isEqualByComparingTo("100");
    }

    @Test
    void devolver_dejaElCobroDiciendoLoQueDeVerdadCubre() {
        Tratamiento t = tratamiento(new BigDecimal("50"), 10, new BigDecimal("500"));
        when(tratamientoRepository.findById(1L)).thenReturn(Optional.of(t));
        Paciente paciente = paciente(BigDecimal.ZERO);
        when(pacienteRepository.findById(1L)).thenReturn(Optional.of(paciente));
        when(sesionRepository.findByTratamientoIdWithCita(1L)).thenReturn(List.of());
        when(catMetodoPagoRepository.findAll()).thenReturn(List.of());

        Pago cobro = pagoParaTratamiento(1L, new BigDecimal("100"));
        cobro.setId(7L);
        cobro.setTrajoDinero(true);
        cobro.setMontoAplicado(new BigDecimal("100"));
        cobro.setSaldoPrevio(BigDecimal.ZERO);
        cobro.setSaldoGenerado(BigDecimal.ZERO);
        when(repository.findById(7L)).thenReturn(Optional.of(cobro));

        Pago devolucion = service.devolver(7L);

        assertThat(t.getTotalCobrado()).isEqualByComparingTo("400");
        assertThat(cobro.getMontoAplicado()).isEqualByComparingTo("0");
        // Sale por el mostrador: no se le reconoce credito encima.
        assertThat(cobro.getSaldoGenerado()).isEqualByComparingTo("0");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("0");
        // Y la constancia de que el dinero salio se graba igual. No sirve para cuadrar —nace
        // con monto_aplicado en 0—, solo para dejar rastro.
        assertThat(devolucion).isNotNull();
        assertThat(devolucion.getMontoRecibido()).isEqualByComparingTo("100");
        assertThat(devolucion.getMontoAplicado()).isEqualByComparingTo("0");
        assertThat(devolucion.getEsDevolucion()).isTrue();
    }
}
