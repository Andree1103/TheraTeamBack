package com.therateam.therateam.service;

import com.therateam.therateam.model.*;
import com.therateam.therateam.repository.*;
import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Una sesion que el paciente perdio por no venir ya no se le debe.
 *
 * El paquete de GONZALO AUQUI AGUILAR decia "3/6" cuando le quedaba UNA: 3 atendidas, 2
 * inasistencias y 1 por dar. La clinica lo zanjo el 11/12/2026 — se descuenta en los dos casos,
 * se le haya cobrado la penalidad o no.
 *
 * La cuenta vive ahora en la base (trigger tg_sesiones_usadas), asi que lo que se puede
 * comprobar sin levantar Postgres son dos cosas, y las dos importan: que el servicio deje la
 * cita y la sesion en el estado del que la base tira, y que la regla escrita en SQL y la escrita
 * en Java sigan diciendo lo mismo.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InasistenciaGastaLaSesionTest {

    @Mock AtencionClinicaRepository repository;
    @Mock AtencionMetricaRepository metricaRepository;
    @Mock CitaRepository citaRepository;
    @Mock SesionRepository sesionRepository;
    @Mock CatEstadoSesionRepository catEstadoSesionRepository;
    @Mock CatEstadoCitaRepository catEstadoCitaRepository;
    @Mock CatEstadoPagoCitaRepository catEstadoPagoCitaRepository;
    @Mock CitaService citaService;
    @Mock CitaHistorialRepository citaHistorialRepository;
    @Mock UsuarioRepository usuarioRepository;

    @InjectMocks AtencionClinicaService service;

    private static CatEstadoSesion estadoSesion(long id, String key) {
        CatEstadoSesion e = new CatEstadoSesion();
        e.setId(id); e.setKey(key); e.setNombre(key);
        return e;
    }

    private static CatEstadoCita estadoCita(long id, String key) {
        CatEstadoCita e = new CatEstadoCita();
        e.setId(id); e.setKey(key); e.setNombre(key);
        return e;
    }

    /** Una cita de paquete programada y pagada, que es como llega una inasistencia. */
    private Cita citaDePaquete() {
        Tratamiento t = new Tratamiento();
        t.setId(95L); t.setNombre("Fisica Postural"); t.setTotalSesiones(6);

        Sesion s = new Sesion();
        s.setId(733L); s.setNumero(2); s.setTratamiento(t);
        s.setEstado(estadoSesion(1L, "PENDIENTE_AGENDAR"));

        Cita c = new Cita();
        c.setId(3103L); c.setSesion(s); c.setEstado(estadoCita(1L, "PROGRAMADA"));
        c.setPrecio(new BigDecimal("45.00")); c.setMontoPagado(new BigDecimal("45.00"));
        s.setCitaActiva(c);
        return c;
    }

    private void catalogosDisponibles() {
        when(catEstadoCitaRepository.findByKey("NO_ASISTIO"))
                .thenReturn(Optional.of(estadoCita(5L, "NO_ASISTIO")));
        when(catEstadoCitaRepository.findByKey("PROGRAMADA"))
                .thenReturn(Optional.of(estadoCita(1L, "PROGRAMADA")));
        when(catEstadoSesionRepository.findByKey("NO_ASISTIO"))
                .thenReturn(Optional.of(estadoSesion(4L, "NO_ASISTIO")));
        when(catEstadoSesionRepository.findByKey("PENDIENTE_AGENDAR"))
                .thenReturn(Optional.of(estadoSesion(1L, "PENDIENTE_AGENDAR")));
        when(catEstadoPagoCitaRepository.findByKey("DESCONTADA"))
                .thenReturn(Optional.of(new CatEstadoPagoCita()));
        when(repository.save(any(AtencionClinica.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void laSesionDeQuienNoVinoDejaDeFigurarPendienteDeAgendar() {
        Cita cita = citaDePaquete();
        when(citaRepository.findById(3103L)).thenReturn(Optional.of(cita));
        when(repository.findByCitaId(3103L)).thenReturn(Optional.empty());
        catalogosDisponibles();

        service.registrarInasistencia(3103L, "No aviso", null, false);

        assertThat(cita.getEstado().getKey()).isEqualTo("NO_ASISTIO");
        ArgumentCaptor<Sesion> guardada = ArgumentCaptor.forClass(Sesion.class);
        verify(sesionRepository).save(guardada.capture());
        assertThat(guardada.getValue().getEstado().getKey())
                .as("la sesion perdida no esta esperando hueco")
                .isEqualTo("NO_ASISTIO");
    }

    @Test
    void deshacerLaInasistenciaLeDevuelveLaSesionAlPaciente() {
        Cita cita = citaDePaquete();
        cita.setEstado(estadoCita(5L, "NO_ASISTIO"));
        cita.getSesion().setEstado(estadoSesion(4L, "NO_ASISTIO"));

        AtencionClinica atencion = new AtencionClinica();
        atencion.setId(7L); atencion.setCita(cita); atencion.setTipo("INASISTENCIA");
        when(repository.findById(7L)).thenReturn(Optional.of(atencion));
        catalogosDisponibles();

        assertThat(service.delete(7L)).isTrue();

        assertThat(cita.getEstado().getKey()).isEqualTo("PROGRAMADA");
        ArgumentCaptor<Sesion> guardada = ArgumentCaptor.forClass(Sesion.class);
        verify(sesionRepository).save(guardada.capture());
        assertThat(guardada.getValue().getEstado().getKey()).isEqualTo("PENDIENTE_AGENDAR");
    }

    /**
     * La penalidad se cobra por no venir. Si la inasistencia se deshace, ese dinero vuelve a ser
     * el cobro normal de la sesion: dejarla DESCONTADA sobre una cita Programada no es ningun
     * estado real.
     */
    @Test
    void deshacerLaInasistenciaQuitaLaPenalidad() {
        Cita cita = citaDePaquete();
        cita.setEstado(estadoCita(5L, "NO_ASISTIO"));
        CatEstadoPagoCita descontada = new CatEstadoPagoCita();
        descontada.setKey("DESCONTADA");
        cita.setEstadoPago(descontada);

        AtencionClinica atencion = new AtencionClinica();
        atencion.setId(9L); atencion.setCita(cita); atencion.setTipo("INASISTENCIA");
        when(repository.findById(9L)).thenReturn(Optional.of(atencion));
        catalogosDisponibles();

        service.delete(9L);

        verify(citaService).recalcularEstadoPago(cita);
    }

    @Test
    void borrarUnNoSeMarcoNoLeToca() {
        Cita cita = citaDePaquete();
        AtencionClinica atencion = new AtencionClinica();
        atencion.setId(8L); atencion.setCita(cita); atencion.setTipo("NO_MARCO");
        when(repository.findById(8L)).thenReturn(Optional.of(atencion));
        catalogosDisponibles();

        service.delete(8L);

        verify(sesionRepository, never()).save(any(Sesion.class));
    }

    @Test
    void loQueGastaLaSesionYLoQueNo() {
        assertThat(EstadosDeCita.GASTAN_LA_SESION)
                .contains("ASISTIDA", "NO_ASISTIO")
                .doesNotContain("ANULADA", "REPROGRAMADA", "PROGRAMADA", "CONFIRMADA");
    }

    /**
     * El numero lo escribe la base. Si alguien le quita el insertable=false/updatable=false,
     * Hibernate volveria a mandar el valor que tenga en memoria en cada save del paquete y
     * pisaria lo que acaba de calcular el trigger — en silencio, y solo a veces.
     */
    @Test
    void javaNoPuedeEscribirElContador() throws NoSuchFieldException {
        Field f = Tratamiento.class.getDeclaredField("sesionesUsadas");
        Column col = f.getAnnotation(Column.class);
        assertThat(col).isNotNull();
        assertThat(col.name()).isEqualTo("sesiones_atendidas");
        assertThat(col.insertable()).isFalse();
        assertThat(col.updatable()).isFalse();
    }

    /**
     * La misma regla esta escrita dos veces: en SQL (la funcion sesiones_usadas_de, que es la que
     * manda) y en JPQL (SesionRepository.contarSesionesUsadas, que es la que usan los sitios que
     * necesitan el numero al dia en mitad de una operacion). Si se separan, la pantalla y la base
     * dicen cosas distintas del mismo paquete y nadie se entera.
     */
    @Test
    void elSqlYElJavaCuentanLoMismo() throws IOException {
        Path migracion = Paths.get("db", "migrations",
                "2026-12-11-la-inasistencia-gasta-la-sesion.sql");
        assertThat(migracion).exists();
        String sql = Files.readString(migracion, StandardCharsets.UTF_8);

        Matcher m = Pattern.compile("e\\.key IN \\(([^)]*)\\)").matcher(sql);
        assertThat(m.find()).as("la funcion SQL filtra por e.key").isTrue();
        Set<String> enSql = Pattern.compile(",").splitAsStream(m.group(1))
                .map(s -> s.trim().replace("'", ""))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());

        assertThat(enSql)
                .as("db/migrations/2026-12-11 y EstadosDeCita.GASTAN_LA_SESION tienen que decir"
                    + " lo mismo: si cambias una, cambia la otra.")
                .isEqualTo(Set.copyOf(EstadosDeCita.GASTAN_LA_SESION));

        assertThat(sql)
                .as("la inasistencia devuelta sale del paquete, no se gasta")
                .contains("con_devolucion")
                .contains("monto_devuelto");

        String jpql = Files.readString(
                Paths.get("src", "main", "java", "com", "therateam", "therateam",
                          "repository", "SesionRepository.java"), StandardCharsets.UTF_8);
        assertThat(jpql)
                .as("la consulta de Java tiene que excluir la devuelta igual que el SQL")
                .contains("a.conDevolucion = false")
                .contains("a.montoDevuelto <= 0");
    }

    /** Nadie deberia volver a sumar o restar de uno en uno. */
    @Test
    void yaNadieLlevaElContadorAMano() throws IOException {
        List<Path> fuentes = List.of(
                Paths.get("src/main/java/com/therateam/therateam/service/AtencionClinicaService.java"),
                Paths.get("src/main/java/com/therateam/therateam/service/CitaService.java"));
        for (Path f : fuentes) {
            assertThat(Files.readString(f, StandardCharsets.UTF_8))
                    .as(f.getFileName() + " no puede escribir el contador: lo lleva la base")
                    .doesNotContain("setSesionesUsadas(");
        }
    }
}
