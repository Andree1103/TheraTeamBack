package com.therateam.therateam.service;

import com.therateam.therateam.model.CatEstadoCita;
import com.therateam.therateam.model.CatEstadoPagoCita;
import com.therateam.therateam.model.Cita;
import com.therateam.therateam.model.Paciente;
import com.therateam.therateam.model.Pago;
import com.therateam.therateam.model.Sesion;
import com.therateam.therateam.model.Tratamiento;
import com.therateam.therateam.repository.CatEstadoPagoCitaRepository;
import com.therateam.therateam.repository.CitaRepository;
import com.therateam.therateam.repository.PacienteRepository;
import com.therateam.therateam.repository.PagoRepository;
import com.therateam.therateam.repository.SesionRepository;
import com.therateam.therateam.repository.TratamientoRepository;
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
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Bajarle el precio a una cita ya cobrada no puede hacer desaparecer dinero.
 *
 * Es el caso de CRISTOPHER ROLANDO CASTILLO ZUÑIGA: pago S/ 30 por una terapia de S/ 25 y los
 * S/ 5 de vuelto no aparecieron por ningun lado. No fue un error de quien cobro — la cita no
 * tenia precio (su tipo de terapia no tiene precio recomendado y recepcion no puede fijarlo al
 * crear), asi que el importe cobrado paso a ser su precio: 30. Cuando despues se le escribio el
 * precio de verdad, 25, la cita se quedo con 30 cobrados sobre un precio de 25 y esos 5 no
 * estaban en el saldo del paciente ni en ninguna otra parte.
 *
 * Le habia pasado a 8 citas en produccion, por S/ 89 en total.
 *
 * Los mocks que no se usan se dejan pasar (LENIENT) a proposito: CitaService arrastra mas de
 * veinte dependencias y aqui solo importa a donde va el excedente.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CitaServicePrecioBajadoTest {

    @Mock private CitaRepository citaRepository;
    @Mock private PacienteRepository pacienteRepository;
    @Mock private TratamientoRepository tratamientoRepository;
    @Mock private SesionRepository sesionRepository;
    @Mock private CatEstadoPagoCitaRepository catEstadoPagoCitaRepository;
    @Mock private PagoRepository pagoRepository;
    @Mock private SaldoMovimientoService saldoMovimientoService;
    @Mock private LibroService libro;
    @Mock private PagoService pagoService;

    @InjectMocks private CitaService service;

    /**
     * Quitarle a los cobros el dinero que dejan de cubrir lo hace PagoService, y aqui esta
     * mockeado. Se le enchufa la regla de verdad —la misma clase que usa en produccion— en vez
     * de reescribirla en el test: si se copiara, el dia que cambie la regla este test seguiria
     * comprobando la vieja y diria que todo va bien. La puerta en si tiene sus propias pruebas
     * en RetiroDeLoAplicadoTest.
     */
    @org.junit.jupiter.api.BeforeEach
    void laPuertaDeRetiroEsLaDeVerdad() {
        lenient().when(pagoService.retirarDeLoAplicado(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenAnswer(i -> RetiroDeLoAplicado.retirar(i.getArgument(0), i.getArgument(1), i.getArgument(2)));
    }

    private static final long CITA_ID = 3852L;
    private static final long PACIENTE_ID = 14718L;

    private Paciente paciente(String saldo) {
        Paciente p = new Paciente();
        p.setId(PACIENTE_ID);
        p.setSaldoAFavor(new BigDecimal(saldo));
        lenient().when(pacienteRepository.findById(PACIENTE_ID)).thenReturn(Optional.of(p));
        lenient().when(pacienteRepository.save(any(Paciente.class))).thenAnswer(i -> i.getArgument(0));
        return p;
    }

    /** Una cita ya cobrada, con el precio que el cobro le dejo puesto. */
    private Cita citaCobrada(String precio, String pagado) {
        CatEstadoCita programada = new CatEstadoCita();
        programada.setKey("PROGRAMADA");

        Cita c = new Cita();
        c.setId(CITA_ID);
        c.setEstado(programada);
        c.setPrecio(new BigDecimal(precio));
        c.setMontoPagado(new BigDecimal(pagado));
        c.setFechaInicio(LocalDateTime.of(2026, 11, 26, 19, 0));
        c.setFechaFin(LocalDateTime.of(2026, 11, 26, 20, 0));
        lenient().when(citaRepository.findById(CITA_ID)).thenReturn(Optional.of(c));
        lenient().when(citaRepository.save(any(Cita.class))).thenAnswer(i -> i.getArgument(0));

        for (String key : new String[]{"PAGADA", "PARCIAL", "SIN_PAGO"}) {
            CatEstadoPagoCita e = new CatEstadoPagoCita();
            e.setKey(key);
            lenient().when(catEstadoPagoCitaRepository.findByKey(key)).thenReturn(Optional.of(e));
        }
        return c;
    }

    /**
     * El cobro que dejo ese dinero en la cita. Hace falta de verdad: sin un pago detras no hay
     * nada que respalde el credito, y el sistema no se lo inventa.
     */
    private Pago cobroDe(Cita cita, String recibido, String aplicado) {
        Pago p = new Pago();
        p.setId(900L);
        p.setMontoRecibido(new BigDecimal(recibido));
        p.setMontoAplicado(new BigDecimal(aplicado));
        p.setSaldoPrevio(BigDecimal.ZERO);
        p.setSaldoGenerado(BigDecimal.ZERO);
        lenient().when(pagoRepository.findByCitaId(cita.getId())).thenReturn(List.of(p));
        lenient().when(pagoRepository.save(any(Pago.class))).thenAnswer(i -> i.getArgument(0));
        return p;
    }

    /** La edicion que llega del PUT: mismo horario y estado, solo cambia el precio. */
    private Cita edicionConPrecio(Cita original, String precioNuevo) {
        Cita data = new Cita();
        data.setEstado(original.getEstado());
        data.setFechaInicio(original.getFechaInicio());
        data.setFechaFin(original.getFechaFin());
        data.setPrecio(new BigDecimal(precioNuevo));
        return data;
    }

    @Test
    void bajar_el_precio_de_una_cita_cobrada_devuelve_el_exceso_al_saldo_del_paciente() {
        Paciente p = paciente("0");
        Cita cita = citaCobrada("30", "30");
        cita.setPaciente(p);
        Pago cobro = cobroDe(cita, "30", "30");

        service.update(CITA_ID, edicionConPrecio(cita, "25"));

        assertThat(cita.getPrecio()).isEqualByComparingTo("25");
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("25");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PAGADA");
        assertThat(p.getSaldoAFavor()).isEqualByComparingTo("5");

        ArgumentCaptor<BigDecimal> delta = ArgumentCaptor.forClass(BigDecimal.class);
        verify(saldoMovimientoService).registrar(eq(p), delta.capture(), any(), any(), any(), any());
        assertThat(delta.getValue()).isEqualByComparingTo("5");

        // El pago deja de atribuirle los 5 a la cita y los declara saldo generado. Si no, el
        // reconciliador (CuadreService) veria la cita en 25 y sus pagos en 30, y al "corregir"
        // le devolveria los 5 encima — quedandose el paciente con esos 5 dos veces.
        assertThat(cobro.getMontoRecibido()).isEqualByComparingTo("30");
        assertThat(cobro.getMontoAplicado()).isEqualByComparingTo("25");
        assertThat(cobro.getSaldoGenerado()).isEqualByComparingTo("5");

        // Y el libro lo cuenta con un asiento nuevo, no reescribiendo el viejo.
        verify(libro).anulacionAFavor(eq(PACIENTE_ID), eq(900L), eq(new BigDecimal("5")),
                eq(new BigDecimal("5")), eq(CITA_ID), eq(null), any());
    }

    /**
     * Si el cobro no tenia dinero detras no se le reconoce credito: seria regalarle al paciente
     * algo que nunca puso. Mismo criterio que al anular una cita cobrada sin que entrara plata.
     */
    @Test
    void sin_dinero_detras_del_cobro_no_se_le_crea_saldo() {
        Paciente p = paciente("0");
        Cita cita = citaCobrada("30", "30");
        cita.setPaciente(p);
        cobroDe(cita, "0", "30");   // constancia: ni efectivo ni saldo consumido

        service.update(CITA_ID, edicionConPrecio(cita, "25"));

        assertThat(cita.getMontoPagado()).isEqualByComparingTo("25");
        assertThat(p.getSaldoAFavor()).isEqualByComparingTo("0");
        verify(saldoMovimientoService, never()).registrar(any(), any(), any(), any(), any(), any());
    }

    /** El saldo que ya tenia no se pierde: el excedente se suma a lo suyo. */
    @Test
    void el_exceso_se_suma_al_saldo_que_el_paciente_ya_tenia() {
        Paciente p = paciente("40");
        Cita cita = citaCobrada("80", "80");
        cita.setPaciente(p);
        cobroDe(cita, "80", "80");

        service.update(CITA_ID, edicionConPrecio(cita, "60"));

        assertThat(p.getSaldoAFavor()).isEqualByComparingTo("60");
    }

    /**
     * Subir el precio es lo contrario: el paciente debe mas, no le sobra nada. La cita pasa a
     * PARCIAL y el saldo no se toca.
     */
    @Test
    void subir_el_precio_no_mueve_el_saldo_y_deja_la_cita_debiendo() {
        Paciente p = paciente("0");
        Cita cita = citaCobrada("30", "30");
        cita.setPaciente(p);

        service.update(CITA_ID, edicionConPrecio(cita, "50"));

        assertThat(cita.getMontoPagado()).isEqualByComparingTo("30");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PARCIAL");
        assertThat(p.getSaldoAFavor()).isEqualByComparingTo("0");
        verify(saldoMovimientoService, never()).registrar(any(), any(), any(), any(), any(), any());
    }

    /** Bajar el precio sin llegar por debajo de lo cobrado no devuelve nada. */
    @Test
    void bajar_el_precio_por_encima_de_lo_cobrado_no_devuelve_nada() {
        Paciente p = paciente("0");
        Cita cita = citaCobrada("80", "40");
        cita.setPaciente(p);

        service.update(CITA_ID, edicionConPrecio(cita, "60"));

        assertThat(cita.getMontoPagado()).isEqualByComparingTo("40");
        assertThat(cita.getEstadoPago().getKey()).isEqualTo("PARCIAL");
        assertThat(p.getSaldoAFavor()).isEqualByComparingTo("0");
        verify(saldoMovimientoService, never()).registrar(any(), any(), any(), any(), any(), any());
    }

    /**
     * Si la cita es de un paquete, el excedente tambien se le quita al paquete.
     *
     * total_cobrado es lo que respalda el dinero que muestran las citas del paquete. Si se
     * devolviera el excedente al saldo dejando el total arriba, el paquete quedaria diciendo que
     * tiene cobrado mas de lo que suman sus citas — y la reconciliacion de RepartoPaqueteService
     * volveria a posar esos soles sobre la cita en el siguiente cobro, deshaciendo la devolucion.
     */
    @Test
    void en_una_cita_de_paquete_el_exceso_tambien_baja_del_total_cobrado() {
        Paciente p = paciente("0");
        Cita cita = citaCobrada("57", "57");
        cita.setPaciente(p);
        cobroDe(cita, "57", "57");

        Tratamiento paquete = new Tratamiento();
        paquete.setId(106L);
        paquete.setTotalSesiones(5);
        paquete.setPrecioPorSesion(new BigDecimal("57"));
        paquete.setTotalCobrado(new BigDecimal("285"));
        Sesion s = new Sesion();
        s.setNumero(3);
        s.setTratamiento(paquete);
        cita.setSesion(s);

        lenient().when(tratamientoRepository.findById(106L)).thenReturn(Optional.of(paquete));
        lenient().when(tratamientoRepository.save(any(Tratamiento.class))).thenAnswer(i -> i.getArgument(0));

        service.update(CITA_ID, edicionConPrecio(cita, "47"));

        assertThat(cita.getMontoPagado()).isEqualByComparingTo("47");
        assertThat(p.getSaldoAFavor()).isEqualByComparingTo("10");
        assertThat(paquete.getTotalCobrado()).isEqualByComparingTo("275");
    }

    /** Sin precio nuevo en el PUT no se toca nada: quien no tiene permiso de precios no lo manda. */
    @Test
    void una_edicion_que_no_trae_precio_no_mueve_dinero() {
        Paciente p = paciente("0");
        Cita cita = citaCobrada("30", "30");
        cita.setPaciente(p);

        Cita data = new Cita();
        data.setEstado(cita.getEstado());
        data.setFechaInicio(cita.getFechaInicio());
        data.setFechaFin(cita.getFechaFin());

        service.update(CITA_ID, data);

        assertThat(cita.getPrecio()).isEqualByComparingTo("30");
        assertThat(cita.getMontoPagado()).isEqualByComparingTo("30");
        assertThat(p.getSaldoAFavor()).isEqualByComparingTo("0");
        verify(sesionRepository, never()).renumerarPorFechaDeCita(anyLong());
    }
}
