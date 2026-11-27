package com.therateam.therateam.service;

import com.therateam.therateam.dto.CitaRapidaRequest;
import com.therateam.therateam.model.CatEstadoCita;
import com.therateam.therateam.model.CatEstadoPagoCita;
import com.therateam.therateam.model.CatMetodoPago;
import com.therateam.therateam.model.Cita;
import com.therateam.therateam.model.Paciente;
import com.therateam.therateam.model.Pago;
import com.therateam.therateam.model.Sesion;
import com.therateam.therateam.model.Terapeuta;
import com.therateam.therateam.model.Tratamiento;
import com.therateam.therateam.repository.CatEstadoCitaRepository;
import com.therateam.therateam.repository.CatEstadoPagoCitaRepository;
import com.therateam.therateam.repository.CatMetodoPagoRepository;
import com.therateam.therateam.repository.CitaRepository;
import com.therateam.therateam.repository.PacienteRepository;
import com.therateam.therateam.repository.PagoRepository;
import com.therateam.therateam.repository.SesionRepository;
import com.therateam.therateam.repository.TerapeutaRepository;
import com.therateam.therateam.repository.TratamientoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Cobrar en el mismo momento de crear la cita (POST /api/citas/rapida con crearPago).
 *
 * Era la otra puerta por la que se perdia el mismo dinero que arreglo
 * CitaServicePrecioBajadoTest: el importe entraba entero en la cita sin compararlo con su
 * precio, asi que cobrar S/ 30 por una cita de S/ 25 dejaba la cita valiendo 25 con 30 encima y
 * los 5 no llegaban al saldo de nadie. Nunca llego a pasar en produccion —las pantallas crean la
 * cita y luego llaman a /api/pagos, que si lo hacia bien— pero el endpoint sigue publicado y
 * "hoy nadie lo llama" no es lo mismo que "no se puede llamar".
 *
 * De paso cubre dos cosas mas que ese camino se dejaba: que el cobro llegue al libro, y que un
 * crearPago sin pago inmediato no grabe un cobro fantasma.
 *
 * Los mocks que no se usan se dejan pasar (LENIENT) a proposito: CitaService arrastra mas de
 * veinte dependencias y aqui solo importa por donde va el dinero de ese cobro.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CitaServiceCobroAlCrearTest {

    @Mock private CitaRepository citaRepository;
    @Mock private PacienteRepository pacienteRepository;
    @Mock private TerapeutaRepository terapeutaRepository;
    @Mock private TratamientoRepository tratamientoRepository;
    @Mock private CatEstadoCitaRepository catEstadoCitaRepository;
    @Mock private CatEstadoPagoCitaRepository catEstadoPagoCitaRepository;
    @Mock private CatMetodoPagoRepository catMetodoPagoRepository;
    @Mock private PagoRepository pagoRepository;
    @Mock private DisponibilidadService disponibilidadService;
    @Mock private SaldoMovimientoService saldoMovimientoService;
    @Mock private LibroService libro;
    @Mock private CuentaCreditoService cuentaCreditoService;
    @Mock private RepartoPaqueteService repartoPaquete;
    @Mock private SesionRepository sesionRepository;

    @InjectMocks private CitaService service;

    private static final long PACIENTE_ID  = 14718L;
    private static final long TERAPEUTA_ID = 8L;
    private static final long EFECTIVO_ID  = 1L;
    private static final long SIN_PAGO_ID  = 9L;

    private Paciente paciente;

    @BeforeEach
    void setUp() {
        paciente = new Paciente();
        paciente.setId(PACIENTE_ID);
        paciente.setSaldoAFavor(BigDecimal.ZERO);
        lenient().when(pacienteRepository.findById(PACIENTE_ID)).thenReturn(Optional.of(paciente));
        lenient().when(pacienteRepository.save(any(Paciente.class))).thenAnswer(i -> i.getArgument(0));

        Terapeuta t = new Terapeuta();
        t.setId(TERAPEUTA_ID);
        t.setActivo(true);
        lenient().when(terapeutaRepository.findById(TERAPEUTA_ID)).thenReturn(Optional.of(t));

        CatEstadoCita programada = new CatEstadoCita();
        programada.setKey("PROGRAMADA");
        lenient().when(catEstadoCitaRepository.findByKey("PROGRAMADA")).thenReturn(Optional.of(programada));

        for (String key : new String[]{"PAGADA", "PARCIAL", "SIN_PAGO"}) {
            CatEstadoPagoCita e = new CatEstadoPagoCita();
            e.setKey(key);
            lenient().when(catEstadoPagoCitaRepository.findByKey(key)).thenReturn(Optional.of(e));
        }

        // Efectivo entra en caja; "Sin pago" solo deja constancia.
        CatMetodoPago efectivo = new CatMetodoPago();
        efectivo.setId(EFECTIVO_ID);
        efectivo.setNombre("Efectivo");
        efectivo.setCuentaEnCaja(true);
        lenient().when(catMetodoPagoRepository.findById(EFECTIVO_ID)).thenReturn(Optional.of(efectivo));

        CatMetodoPago sinPago = new CatMetodoPago();
        sinPago.setId(SIN_PAGO_ID);
        sinPago.setNombre("Sin pago");
        sinPago.setCuentaEnCaja(false);
        lenient().when(catMetodoPagoRepository.findById(SIN_PAGO_ID)).thenReturn(Optional.of(sinPago));

        // La cita se guarda y se devuelve tal cual, con un id para que el pago pueda colgarse.
        lenient().when(citaRepository.save(any(Cita.class))).thenAnswer(i -> {
            Cita c = i.getArgument(0);
            if (c.getId() == null) c.setId(5000L);
            return c;
        });
        lenient().when(pagoRepository.save(any(Pago.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(disponibilidadService.estaDentroDeHorario(anyLong(), any(), any())).thenReturn(true);
    }

    private CitaRapidaRequest cobro(String precioPorSesion, String precioCita, Long metodoId) {
        CitaRapidaRequest req = new CitaRapidaRequest();
        req.setPacienteId(PACIENTE_ID);
        req.setTerapeutaId(TERAPEUTA_ID);
        req.setFechaInicio(LocalDateTime.now().plusDays(3).withHour(10).withMinute(0).withSecond(0).withNano(0));
        req.setFechaFin(req.getFechaInicio().plusMinutes(45));
        req.setDuracionMinutos(45);
        req.setPrecioPorSesion(precioPorSesion != null ? new BigDecimal(precioPorSesion) : null);
        req.setCrearPago(true);
        req.setPagadoInmediato(true);
        req.setPrecioCita(precioCita != null ? new BigDecimal(precioCita) : null);
        req.setMetodoPagoId(metodoId);
        return req;
    }

    /** La cita tal como quedo guardada: es la misma instancia que se le paso al repositorio. */
    private Cita citaGuardada() {
        ArgumentCaptor<Cita> c = ArgumentCaptor.forClass(Cita.class);
        verify(citaRepository, org.mockito.Mockito.atLeastOnce()).save(c.capture());
        return c.getValue();
    }

    private Pago pagoGuardado() {
        ArgumentCaptor<Pago> p = ArgumentCaptor.forClass(Pago.class);
        verify(pagoRepository).save(p.capture());
        return p.getValue();
    }

    /**
     * El caso del reporte, por esta otra puerta: se cobran S/ 30 por una terapia de S/ 25.
     * La cita se queda con 25 y los 5 van al saldo del paciente.
     */
    @Test
    void cobrar_mas_que_el_precio_deja_el_resto_a_favor_del_paciente() {
        service.crearRapida(cobro("25", "30", EFECTIVO_ID));

        Cita cita = citaGuardada();
        assertThat(cita.getPrecio()).isEqualByComparingTo("25");
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("25");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PAGADA");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("5");

        Pago pago = pagoGuardado();
        assertThat(pago.getMontoRecibido()).isEqualByComparingTo("30");   // por caja entraron 30
        assertThat(pago.getMontoAplicado()).isEqualByComparingTo("25");
        assertThat(pago.getSaldoPrevio()).isEqualByComparingTo("0");
        assertThat(pago.getSaldoGenerado()).isEqualByComparingTo("5");

        ArgumentCaptor<BigDecimal> delta = ArgumentCaptor.forClass(BigDecimal.class);
        verify(saldoMovimientoService).registrar(eq(paciente), delta.capture(), any(), any(), any(), any());
        assertThat(delta.getValue()).isEqualByComparingTo("5");

        // Este cobro no llegaba al libro: creaba su fila de Pago y ningun asiento.
        verify(libro).cobro(pago);
    }

    /** El saldo que el paciente ya tenia no se le consume ni se le pierde: se le suma lo que sobro. */
    @Test
    void el_excedente_se_suma_al_saldo_que_ya_tenia_sin_consumirlo() {
        paciente.setSaldoAFavor(new BigDecimal("40"));

        service.crearRapida(cobro("25", "30", EFECTIVO_ID));

        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("45");
        Pago pago = pagoGuardado();
        assertThat(pago.getSaldoPrevio()).isEqualByComparingTo("40");
        assertThat(pago.getSaldoGenerado()).isEqualByComparingTo("45");
        // saldo_previo == saldo_generado - lo que sobro: no se gasto nada de su credito.
        assertThat(pago.getMontoAplicado()).isEqualByComparingTo("25");
    }

    /** Cobrar justo lo que vale no genera saldo ni movimiento. */
    @Test
    void cobrar_lo_justo_no_genera_saldo() {
        service.crearRapida(cobro("25", "25", EFECTIVO_ID));

        Cita cita = citaGuardada();
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("25");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PAGADA");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("0");
        verify(saldoMovimientoService, never()).registrar(any(), any(), any(), any(), any(), any());
    }

    /** Cobrar menos deja la cita PARCIAL, con la deuda a la vista — no PAGADA de oficio. */
    @Test
    void cobrar_menos_que_el_precio_deja_la_cita_parcial() {
        service.crearRapida(cobro("25", "10", EFECTIVO_ID));

        Cita cita = citaGuardada();
        assertThat(cita.getPrecio()).isEqualByComparingTo("25");
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("10");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PARCIAL");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("0");
    }

    /**
     * Una cita suelta sin precio toma como precio lo que se cobra, igual que al cobrarla desde la
     * pantalla de pagos. Si no, no habria contra que comparar y seria imposible de cobrar.
     */
    @Test
    void una_cita_sin_precio_toma_como_precio_lo_que_se_cobra() {
        service.crearRapida(cobro(null, "30", EFECTIVO_ID));

        Cita cita = citaGuardada();
        assertThat(cita.getPrecio()).isEqualByComparingTo("30");
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("30");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PAGADA");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("0");
    }

    /**
     * Un cobro sin dinero detras ("Sin pago") solo deja constancia de lo que cubre: no se le
     * reconoce un excedente que el paciente nunca puso, y el importe registrado baja a lo
     * aplicado para que el asiento del libro cuadre.
     */
    @Test
    void un_cobro_sin_dinero_detras_no_genera_saldo_ni_registra_de_mas() {
        service.crearRapida(cobro("25", "30", SIN_PAGO_ID));

        Cita cita = citaGuardada();
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("25");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("0");

        Pago pago = pagoGuardado();
        assertThat(pago.getMontoRecibido()).isEqualByComparingTo("25");
        assertThat(pago.getMontoAplicado()).isEqualByComparingTo("25");
        assertThat(pago.getSaldoGenerado()).isEqualByComparingTo("0");
        verify(saldoMovimientoService, never()).registrar(any(), any(), any(), any(), any(), any());
    }

    /**
     * Pedir el pago sin pago inmediato no graba ningun cobro.
     *
     * Antes grababa un Pago por el precio entero y dejaba la cita en SIN_PAGO: la fila decia que
     * habian entrado S/ 30 y la cita que no se habia pagado nada. Ese dinero entraba en los
     * totales del dia por un lado y en ningun sitio por el otro.
     */
    @Test
    void crear_pago_sin_pago_inmediato_no_graba_ningun_cobro() {
        CitaRapidaRequest req = cobro("25", "30", EFECTIVO_ID);
        req.setPagadoInmediato(false);

        service.crearRapida(req);

        Cita cita = citaGuardada();
        assertThat(cita.getMontoPagado()).isNull();
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("SIN_PAGO");
        verify(pagoRepository, never()).save(any(Pago.class));
        verify(libro, never()).cobro(any());
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("0");
    }

    /**
     * En una cita de paquete lo que se puede cobrar es lo que le queda por cobrar al paquete, no
     * el precio de la sesion por si solo: un paquete de 2x50 con 90 ya cobrados solo admite 10
     * mas, y el resto del importe queda a favor del paciente en vez de inflar su total cobrado.
     */
    @Test
    void en_una_cita_de_paquete_no_se_cobra_mas_de_lo_que_le_queda_al_paquete() {
        Tratamiento paquete = new Tratamiento();
        paquete.setId(77L);
        paquete.setTotalSesiones(2);
        paquete.setPrecioPorSesion(new BigDecimal("50"));
        paquete.setTotalCobrado(new BigDecimal("90"));
        lenient().when(tratamientoRepository.findById(77L)).thenReturn(Optional.of(paquete));
        // Una sesion libre esperando cita: asi no hace falta que el test cree ninguna.
        Sesion libre = new Sesion();
        libre.setId(500L);
        libre.setNumero(2);
        libre.setTratamiento(paquete);
        lenient().when(sesionRepository.findByTratamientoId(77L)).thenReturn(java.util.List.of(libre));
        lenient().when(sesionRepository.save(any(Sesion.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(tratamientoRepository.save(any(Tratamiento.class))).thenAnswer(i -> i.getArgument(0));

        CitaRapidaRequest req = cobro(null, "50", EFECTIVO_ID);
        req.setTratamientoId(77L);

        service.crearRapida(req);

        Pago pago = pagoGuardado();
        assertThat(pago.getMontoRecibido()).isEqualByComparingTo("50");
        assertThat(pago.getMontoAplicado()).isEqualByComparingTo("10");
        assertThat(pago.getSaldoGenerado()).isEqualByComparingTo("40");
        assertThat(paquete.getTotalCobrado()).isEqualByComparingTo("100");
        assertThat(paciente.getSaldoAFavor()).isEqualByComparingTo("40");
    }
}
