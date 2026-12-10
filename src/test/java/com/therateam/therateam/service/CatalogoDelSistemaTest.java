package com.therateam.therateam.service;

import com.therateam.therateam.model.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La lista de claves intocables de {@link BajaLogica} es conocimiento copiado: dice qué filas de
 * catálogo nombra el código, y el código está en otro sitio. Una lista así se queda atrás sola —
 * alguien añade un `findByKey("EN_ESPERA")` meses después y nadie se acuerda de venir aquí.
 *
 * Esta prueba vuelve a hacer la búsqueda sobre las fuentes y falla si aparece una clave que la
 * tabla no conoce. Dicho de otro modo: no se puede escribir un findByKey nuevo sin decidir, a
 * propósito, si esa fila se puede dar de baja o no.
 */
class CatalogoDelSistemaTest {

    /** `catEstadoCitaRepository.findByKey("ANULADA")` → repositorio y clave. */
    private static final Pattern BUSQUEDA_POR_CLAVE =
            Pattern.compile("(\\w+)Repository\\.findByKey\\(\"([A-Z_]+)\"\\)");

    /** El prefijo del repositorio dice de qué catálogo es la clave. */
    private static final Map<String, Class<?>> CATALOGO_DE = Map.of(
            "catEstadoCita",        CatEstadoCita.class,
            "catEstadoSesion",      CatEstadoSesion.class,
            "catEstadoTratamiento", CatEstadoTratamiento.class,
            "catEstadoPagoCita",    CatEstadoPagoCita.class,
            "catModalidad",         CatModalidad.class,
            "catRol",               CatRol.class,
            "catMetodoPago",        CatMetodoPago.class);

    @Test
    void ningunFindByKeyApuntaAUnaClaveQueSePodriaDarDeBaja() throws IOException {
        Path fuentes = Paths.get("src", "main", "java");
        List<String> huerfanas = new ArrayList<>();

        try (Stream<Path> archivos = Files.walk(fuentes)) {
            for (Path f : archivos.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher m = BUSQUEDA_POR_CLAVE.matcher(Files.readString(f, StandardCharsets.UTF_8));
                while (m.find()) {
                    Class<?> catalogo = CATALOGO_DE.get(m.group(1));
                    if (catalogo == null) continue;   // no es un catálogo con baja lógica
                    if (!BajaLogica.clavesDelSistema(catalogo).contains(m.group(2))) {
                        huerfanas.add(catalogo.getSimpleName() + "." + m.group(2)
                                + "  (en " + f.getFileName() + ")");
                    }
                }
            }
        }

        assertThat(huerfanas)
                .as("El código busca estas filas de catálogo por su clave, pero BajaLogica las"
                    + " dejaría dar de baja. Añádelas a DEL_SISTEMA, o quita el findByKey.")
                .isEmpty();
    }

    @Test
    void laTablaNoProtegeCatalogosQueSonConfiguracionDelNegocio() {
        // Áreas, especialidades, tipos de terapia, orígenes, turnos, tipos de terapeuta, monedas,
        // sedes y plantillas son del negocio: ahí no manda nadie más que quien configura.
        for (Class<?> libre : List.of(CatArea.class, CatEspecialidad.class, TipoTerapia.class,
                CatOrigen.class, CatTurno.class, CatTipoTerapeuta.class, CatMoneda.class,
                Sede.class, PlantillaPaquete.class)) {
            assertThat(BajaLogica.clavesDelSistema(libre))
                    .as("%s es configuración del negocio: no debería tener claves intocables",
                            libre.getSimpleName())
                    .isEmpty();
        }
    }
}
