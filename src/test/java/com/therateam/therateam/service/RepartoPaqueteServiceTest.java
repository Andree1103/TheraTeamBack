package com.therateam.therateam.service;

import com.therateam.therateam.model.CatEstadoPagoCita;
import com.therateam.therateam.model.Cita;
import com.therateam.therateam.model.Sesion;
import com.therateam.therateam.model.Tratamiento;
import com.therateam.therateam.repository.CatEstadoPagoCitaRepository;
import com.therateam.therateam.repository.CitaRepository;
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
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Quién se queda con cada sol de un paquete.
 *
 * Dos trabajos distintos: repartir dinero nuevo entre las sesiones, y reconciliar —devolver a las
 * sesiones el dinero que el paquete ya tenía cobrado pero que no está posado en ninguna cita—.
 *
 * Lo segundo es lo que arregla la cita imposible de cobrar: una sesión que nace después de que el
 * paquete ya cobró se queda en cero, el paquete no debe nada, y cualquier intento de cobrarla se
 * convertía en saldo a favor mientras la cita seguía diciendo PARCIAL.
 */
@ExtendWith(MockitoExtension.class)
class RepartoPaqueteServiceTest {

    @Mock private TratamientoRepository tratamientoRepository;
    @Mock private SesionRepository sesionRepository;
    @Mock private CitaRepository citaRepository;
    @Mock private CatEstadoPagoCitaRepository catEstadoPagoCitaRepository;

    private RepartoPaqueteService service;

    @BeforeEach
    void setUp() {
        service = new RepartoPaqueteService(tratamientoRepository, sesionRepository,
                citaRepository, catEstadoPagoCitaRepository);
        CatEstadoPagoCita pagada = new CatEstadoPagoCita(); pagada.setKey("PAGADA");
        CatEstadoPagoCita parcial = new CatEstadoPagoCita(); parcial.setKey("PARCIAL");
        lenient().when(catEstadoPagoCitaRepository.findByKey("PAGADA")).thenReturn(Optional.of(pagada));
        lenient().when(catEstadoPagoCitaRepository.findByKey("PARCIAL")).thenReturn(Optional.of(parcial));
    }

    private Sesion sesionConCita(int numero, Long citaId, BigDecimal precio, BigDecimal pagado) {
        Cita c = new Cita();
        c.setId(citaId);
        c.setPrecio(precio);
        c.setMontoPagado(pagado);
        Sesion s = new Sesion();
        s.setNumero(numero);
        s.setCitaActiva(c);
        return s;
    }

    private Tratamiento paquete(BigDecimal precioPorSesion, int totalSesiones, BigDecimal cobrado) {
        Tratamiento t = new Tratamiento();
        t.setId(1L);
        t.setPrecioPorSesion(precioPorSesion);
        t.setTotalSesiones(totalSesiones);
        t.setTotalCobrado(cobrado);
        return t;
    }

    @Test
    void repartir_llenaLasSesionesEnOrdenYDejaLaUltimaParcial() {
        Sesion s1 = sesionConCita(1, 101L, new BigDecimal("57"), BigDecimal.ZERO);
        Sesion s2 = sesionConCita(2, 102L, new BigDecimal("57"), BigDecimal.ZERO);
        Sesion s3 = sesionConCita(3, 103L, new BigDecimal("57"), BigDecimal.ZERO);
        when(sesionRepository.findByTratamientoIdWithCita(1L)).thenReturn(List.of(s1, s2, s3));

        service.repartir(1L, new BigDecimal("100"), new BigDecimal("57"));

        assertThat(s1.getCitaActiva().getMontoPagado()).isEqualByComparingTo("57");
        assertThat(s1.getCitaActiva().getEstadoPago().getKey()).isEqualTo("PAGADA");
        assertThat(s2.getCitaActiva().getMontoPagado()).isEqualByComparingTo("43");
        assertThat(s2.getCitaActiva().getEstadoPago().getKey()).isEqualTo("PARCIAL");
        assertThat(s3.getCitaActiva().getMontoPagado()).isEqualByComparingTo("0");
        assertThat(s3.getCitaActiva().getEstadoPago()).isNull();
    }

    /**
     * El caso de LIAM MAURICIO VILLAVICENCIO DELGADO: paquete de 5x57 cobrado entero, pero una de
     * las sesiones nació después del cobro y quedó en 20 de 57. Los 37 que faltan están contados
     * en el paquete y no en ninguna cita; reconciliar se los devuelve.
     */
    @Test
    void reconciliar_devuelveALaSesionNuevaElDineroQueElPaqueteYaTeniaCobrado() {
        when(tratamientoRepository.findById(1L))
                .thenReturn(Optional.of(paquete(new BigDecimal("57"), 5, new BigDecimal("285"))));
        Sesion s1 = sesionConCita(1, 101L, new BigDecimal("57"), new BigDecimal("57"));
        Sesion s2 = sesionConCita(2, 102L, new BigDecimal("57"), new BigDecimal("57"));
        Sesion s3 = sesionConCita(3, 103L, new BigDecimal("57"), new BigDecimal("20"));
        Sesion s4 = sesionConCita(4, 104L, new BigDecimal("57"), new BigDecimal("57"));
        Sesion s5 = sesionConCita(5, 105L, new BigDecimal("57"), new BigDecimal("57"));
        when(sesionRepository.findByTratamientoIdWithCita(1L)).thenReturn(List.of(s1, s2, s3, s4, s5));

        service.reconciliar(1L);

        assertThat(s3.getCitaActiva().getMontoPagado()).isEqualByComparingTo("57");
        assertThat(s3.getCitaActiva().getEstadoPago().getKey()).isEqualTo("PAGADA");
    }

    @Test
    void reconciliar_noTocaNadaSiLasCuentasYaCuadran() {
        when(tratamientoRepository.findById(1L))
                .thenReturn(Optional.of(paquete(new BigDecimal("50"), 2, new BigDecimal("100"))));
        Sesion s1 = sesionConCita(1, 101L, new BigDecimal("50"), new BigDecimal("50"));
        Sesion s2 = sesionConCita(2, 102L, new BigDecimal("50"), new BigDecimal("50"));
        when(sesionRepository.findByTratamientoIdWithCita(1L)).thenReturn(List.of(s1, s2));

        service.reconciliar(1L);

        // Nadie volvio a escribir el estado: si lo hubiera tocado, dejaria PAGADA puesta.
        assertThat(s1.getCitaActiva().getEstadoPago()).isNull();
        assertThat(s2.getCitaActiva().getMontoPagado()).isEqualByComparingTo("50");
    }

    /**
     * Un paquete pagado por adelantado con sesiones todavía sin agendar NO está descuadrado: ese
     * dinero es de las citas que faltan por crear. Repartirlo entre las que ya existen las dejaría
     * pagadas de más y le quitaría el respaldo a las que vengan.
     */
    @Test
    void reconciliar_dejaEnElPaqueteElDineroDeLasSesionesQueAunNoTienenCita() {
        when(tratamientoRepository.findById(1L))
                .thenReturn(Optional.of(paquete(new BigDecimal("50"), 4, new BigDecimal("200"))));
        Sesion s1 = sesionConCita(1, 101L, new BigDecimal("50"), new BigDecimal("50"));
        Sesion s2 = sesionConCita(2, 102L, new BigDecimal("50"), new BigDecimal("50"));
        when(sesionRepository.findByTratamientoIdWithCita(1L)).thenReturn(List.of(s1, s2));

        service.reconciliar(1L);

        assertThat(s1.getCitaActiva().getMontoPagado()).isEqualByComparingTo("50");
        assertThat(s2.getCitaActiva().getMontoPagado()).isEqualByComparingTo("50");
    }

    /**
     * Si las citas tuvieran más de lo cobrado no se les quita nada: una diferencia al revés no
     * sabemos de dónde sale, y dejar una cita pagada en PARCIAL sería peor que no tocarla.
     */
    @Test
    void reconciliar_noLeQuitaDineroAUnaCitaSiLasCitasSumanMasQueLoCobrado() {
        when(tratamientoRepository.findById(1L))
                .thenReturn(Optional.of(paquete(new BigDecimal("50"), 2, new BigDecimal("50"))));
        Sesion s1 = sesionConCita(1, 101L, new BigDecimal("50"), new BigDecimal("50"));
        Sesion s2 = sesionConCita(2, 102L, new BigDecimal("50"), new BigDecimal("50"));
        when(sesionRepository.findByTratamientoIdWithCita(1L)).thenReturn(List.of(s1, s2));

        service.reconciliar(1L);

        assertThat(s1.getCitaActiva().getMontoPagado()).isEqualByComparingTo("50");
        assertThat(s2.getCitaActiva().getMontoPagado()).isEqualByComparingTo("50");
    }
}
