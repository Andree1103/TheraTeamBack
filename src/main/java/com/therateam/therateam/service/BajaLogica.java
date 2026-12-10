package com.therateam.therateam.service;

import com.therateam.therateam.model.*;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Map;
import java.util.Set;

/**
 * Dar de baja una fila de catálogo, que es lo que "Eliminar" hace de verdad en Configuraciones.
 *
 * Antes el borrado era físico y fallaba siempre que la fila se hubiera usado. Las dieciséis
 * tablas de catálogo están apuntadas por alguna llave foránea que bloquea —tipos_terapia por
 * citas, tratamientos, paciente_horario_fijo y plantillas_paquete; cat_metodos_pago por pagos y
 * asiento_lineas; cat_areas por terapeutas; y así— de modo que el DELETE chocaba contra la
 * restricción, el manejador global lo convertía en un 400 "Los datos enviados no son válidos" y
 * en pantalla salía "Error al eliminar", sin decir por qué ni qué hacer.
 *
 * Lo peor no era eso. El único caso en que el borrado SÍ funcionaba era el de la fila que nunca
 * se había usado, y ahí se la llevaba de verdad. Y en cat_roles la llave a rol_modulo_permisos
 * borra en cascada: eliminar un rol que aún no tuviera usuarios se habría llevado en silencio
 * toda su rejilla de permisos. Que la llave foránea viniera fallando nos salvaba de eso por
 * accidente, igual que pasaba con los terapeutas.
 *
 * Ahora no se borra nunca: se apaga `activo`. La fila sigue en la tabla, así que todo lo que ya
 * la apuntaba se sigue leyendo —una cita de agosto conserva el nombre de su tipo de terapia—,
 * deja de ofrecerse para trabajo nuevo, y se puede volver a encender desde la misma pantalla.
 */
public final class BajaLogica {

    private BajaLogica() {}

    /**
     * Claves que el código busca por nombre. Son la maquinaria del sistema, no configuración del
     * negocio: si se apaga "ANULADA", anular una cita se queda sin estado al que pasar.
     *
     * Se puede renombrar una de estas filas o cambiarle el color —eso es presentación— pero no
     * darla de baja. La lista sale de buscar en el código cada literal que coincide con una clave
     * de catálogo; `CatalogoDelSistemaTest` vuelve a hacer esa búsqueda y falla si aparece una
     * clave nueva que esta tabla no conoce, para que no se quede atrás.
     *
     * CANCELADA_PACIENTE y CANCELADA_CLINICA no están: son los dos estados que ya se retiraron
     * en su día y hoy viven con activo=false. El código los menciona para leer citas viejas, no
     * para asignarlos.
     */
    private static final Map<Class<?>, Set<String>> DEL_SISTEMA = Map.of(
            CatEstadoCita.class,        Set.of("PROGRAMADA", "CONFIRMADA", "EN_CURSO", "ASISTIDA",
                                               "NO_ASISTIO", "REPROGRAMADA", "ANULADA"),
            // PENDIENTE no esta hoy en la tabla, pero CitaService y AtencionClinicaService la
            // buscan: si alguien la crea, tampoco se puede apagar.
            CatEstadoSesion.class,      Set.of("PENDIENTE_AGENDAR", "PENDIENTE", "AGENDADA",
                                               "ATENDIDA", "NO_ASISTIO", "REPROGRAMADA"),
            CatEstadoTratamiento.class, Set.of("ACTIVO", "DEUDA", "COMPLETADO", "PAUSADO", "CANCELADO"),
            CatEstadoPagoCita.class,    Set.of("SIN_PAGO", "PAGADA", "PARCIAL", "A_CREDITO", "DESCONTADA"),
            CatModalidad.class,         Set.of("PRESENCIAL", "VIRTUAL", "DOMICILIO"),
            CatRol.class,               Set.of("ADMIN", "TERAPEUTA", "PACIENTE"),
            // DEVOLUCION lo pone el sistema al anular un cobro; ni siquiera se ofrece en el
            // desplegable (CatMetodoPagoService.findAll lo esconde).
            CatMetodoPago.class,        Set.of("DEVOLUCION"));

    /**
     * Apaga la fila. Devuelve false solo si el id no existe, para que el controlador conteste 404
     * como antes; que ya estuviera de baja cuenta como éxito, porque el resultado que pedía quien
     * llamó —que no se pueda elegir— es el que hay.
     *
     * @throws IllegalArgumentException si la fila es parte de la maquinaria del sistema.
     */
    public static <T extends Catalogo> boolean darDeBaja(JpaRepository<T, Long> repositorio, Long id) {
        return repositorio.findById(id).map(fila -> {
            exigirQueNoSeaDelSistema(fila);
            if (Boolean.FALSE.equals(fila.getActivo())) return true;
            fila.setActivo(false);
            repositorio.save(fila);
            return true;
        }).orElse(false);
    }

    /** True si esa fila es de las que el código nombra por su clave. */
    public static boolean esDelSistema(Catalogo fila) {
        if (!(fila instanceof CatalogoConClave conClave) || conClave.getKey() == null) return false;
        Set<String> claves = DEL_SISTEMA.get(desenvolver(fila.getClass()));
        return claves != null && claves.contains(conClave.getKey().trim().toUpperCase());
    }

    /** Las claves intocables de un catálogo. Vacío si ese catálogo es todo configuración. */
    public static Set<String> clavesDelSistema(Class<?> catalogo) {
        return DEL_SISTEMA.getOrDefault(desenvolver(catalogo), Set.of());
    }

    private static void exigirQueNoSeaDelSistema(Catalogo fila) {
        if (!esDelSistema(fila)) return;
        String nombre = fila.getNombre() == null || fila.getNombre().isBlank()
                ? "Este elemento" : fila.getNombre();
        throw new IllegalArgumentException(nombre
                + " es parte del funcionamiento del sistema y no se puede dar de baja: hay partes"
                + " de la aplicación que lo buscan por su clave. Se le puede cambiar el nombre o"
                + " el color desde Editar.");
    }

    /**
     * Hibernate entrega proxies perezosos, que son subclases generadas de la entidad. Sin esto la
     * tabla de arriba no encontraría la clase y las filas del sistema pasarían el control.
     */
    private static Class<?> desenvolver(Class<?> clase) {
        while (clase != null && clase.getName().contains("$HibernateProxy")) clase = clase.getSuperclass();
        return clase;
    }
}
