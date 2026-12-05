package com.therateam.therateam.service;

import com.therateam.therateam.dto.HorarioFijoRequest;
import com.therateam.therateam.model.Paciente;
import com.therateam.therateam.model.PacienteHorarioFijo;
import com.therateam.therateam.model.Terapeuta;
import com.therateam.therateam.model.Usuario;
import com.therateam.therateam.repository.PacienteHorarioFijoRepository;
import com.therateam.therateam.repository.PacienteRepository;
import com.therateam.therateam.repository.TerapeutaRepository;
import com.therateam.therateam.repository.TipoTerapiaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * El horario fijo era el unico de los tres sitios que escriben a futuro que no exigia terapeuta
 * de alta: las citas y los paquetes nuevos ya lo hacian, aqui filtraba solo la pantalla.
 *
 * Lo que de verdad hay que vigilar es la excepcion, porque es facil de romper sin notarlo: esta
 * pantalla reemplaza el horario COMPLETO del paciente, asi que las lineas viejas vuelven a pasar
 * por la validacion en cada guardado. Si la regla no distinguiera la linea vieja de la nueva, un
 * paciente al que se le fue el terapeuta se quedaria con el horario congelado — y eso es justo
 * el caso en que hay que poder tocarlo.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PacienteHorarioFijoBajaTest {

    @Mock private PacienteHorarioFijoRepository repository;
    @Mock private PacienteRepository pacienteRepository;
    @Mock private TerapeutaRepository terapeutaRepository;
    @Mock private TipoTerapiaRepository tipoTerapiaRepository;

    private PacienteHorarioFijoService service;

    private static final Long PACIENTE_ID = 500L;
    private static final Long DE_BAJA_ID = 6L;
    private static final Long DE_ALTA_ID = 9L;
    private static final int MARTES = 2;
    private static final LocalTime LAS_DIEZ = LocalTime.of(10, 0);
    private static final LocalTime LAS_ONCE = LocalTime.of(11, 0);

    @BeforeEach
    void setUp() {
        service = new PacienteHorarioFijoService(
                repository, pacienteRepository, terapeutaRepository, tipoTerapiaRepository);

        Paciente p = new Paciente();
        p.setId(PACIENTE_ID);
        p.setNombre("RAFAELA");
        p.setApellido("CHAHUA CUBILLAS");
        when(pacienteRepository.findById(PACIENTE_ID)).thenReturn(Optional.of(p));

        when(terapeutaRepository.findById(DE_BAJA_ID)).thenReturn(Optional.of(terapeuta(DE_BAJA_ID, "SAYURI", "RIVAS", false)));
        when(terapeutaRepository.findById(DE_ALTA_ID)).thenReturn(Optional.of(terapeuta(DE_ALTA_ID, "SALVADOR", "RODRIGUEZ", true)));

        // Nadie mas ocupa la casilla: lo que se prueba aqui es la baja, no el cupo.
        when(repository.enLaMismaCasilla(anyLong(), any(), any(), anyLong())).thenReturn(List.of());
        when(repository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private Terapeuta terapeuta(Long id, String nombre, String apellido, boolean activo) {
        Usuario u = new Usuario();
        u.setNombre(nombre);
        u.setApellido(apellido);
        Terapeuta t = new Terapeuta();
        t.setId(id);
        t.setUsuario(u);
        t.setActivo(activo);
        return t;
    }

    private HorarioFijoRequest linea(Long terapeutaId, int dia, LocalTime hora) {
        HorarioFijoRequest r = new HorarioFijoRequest();
        r.setTerapeutaId(terapeutaId);
        r.setDiaSemana(dia);
        r.setHoraInicio(hora);
        return r;
    }

    private PacienteHorarioFijo yaGuardada(Long terapeutaId, int dia, LocalTime hora) {
        PacienteHorarioFijo h = new PacienteHorarioFijo();
        h.setTerapeuta(terapeuta(terapeutaId, "SAYURI", "RIVAS", false));
        h.setDiaSemana(dia);
        h.setHoraInicio(hora);
        return h;
    }

    @Test
    void apuntarUnaHoraNuevaConTerapeutaDeBajaFalla() {
        when(repository.delPaciente(PACIENTE_ID)).thenReturn(List.of());

        assertThatThrownBy(() -> service.reemplazar(PACIENTE_ID, List.of(linea(DE_BAJA_ID, MARTES, LAS_DIEZ))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SAYURI RIVAS")
                .hasMessageContaining("de baja")
                .hasMessageContaining("martes");
    }

    @Test
    void laHoraQueYaTeniaConEseTerapeutaSigueGuardandose() {
        // Es el caso real: 20 casillas en produccion quedaron apuntadas a dos terapeutas que
        // salieron. Volver a guardar la ficha del paciente no puede fallar por eso.
        when(repository.delPaciente(PACIENTE_ID)).thenReturn(List.of(yaGuardada(DE_BAJA_ID, MARTES, LAS_DIEZ)));

        var guardadas = service.reemplazar(PACIENTE_ID, List.of(linea(DE_BAJA_ID, MARTES, LAS_DIEZ)));

        assertThat(guardadas).hasSize(1);
        assertThat(guardadas.get(0).getTerapeuta().getId()).isEqualTo(DE_BAJA_ID);
    }

    @Test
    void aEsePacienteSeLePuedeAnadirUnaHoraConOtroTerapeutaSinPerderLaVieja() {
        // Lo que la excepcion tiene que dejar hacer: mientras se reasigna, el paciente convive un
        // rato con la casilla vieja y la nueva.
        when(repository.delPaciente(PACIENTE_ID)).thenReturn(List.of(yaGuardada(DE_BAJA_ID, MARTES, LAS_DIEZ)));

        var guardadas = service.reemplazar(PACIENTE_ID, List.of(
                linea(DE_BAJA_ID, MARTES, LAS_DIEZ),
                linea(DE_ALTA_ID, MARTES, LAS_ONCE)));

        assertThat(guardadas).hasSize(2);
    }

    @Test
    void moverLaMismaHoraDeUnTerapeutaDeBajaAOtraHoraNoCuela() {
        // Misma persona, otra hora: es una casilla nueva, y nadie va a cubrirla.
        when(repository.delPaciente(PACIENTE_ID)).thenReturn(List.of(yaGuardada(DE_BAJA_ID, MARTES, LAS_DIEZ)));

        assertThatThrownBy(() -> service.reemplazar(PACIENTE_ID, List.of(linea(DE_BAJA_ID, MARTES, LAS_ONCE))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("de baja");
    }

    @Test
    void conTerapeutaDeAltaNoEstorba() {
        when(repository.delPaciente(PACIENTE_ID)).thenReturn(List.of());

        var guardadas = service.reemplazar(PACIENTE_ID, List.of(linea(DE_ALTA_ID, MARTES, LAS_DIEZ)));

        assertThat(guardadas).hasSize(1);
    }
}
