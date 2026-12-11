package com.therateam.therateam.model;

import java.util.List;

/**
 * Las claves de estado de cita, agrupadas por la pregunta que se les hace.
 *
 * Existen aqui y no repartidas por cada servicio porque la lista se habia copiado a trozos y los
 * trozos no coincidian: al meter citas sueltas en un paquete se excluian cuatro estados cuando el
 * catalogo tiene ocho que significan "esta cita ya no va". Las canceladas por paciente o por
 * clinica se colaban, y con ellas las dos variantes viejas de inasistencia.
 */
public final class EstadosDeCita {

    private EstadosDeCita() {}

    /**
     * "Esta cita ya no va."
     *
     * Hoy solo se escribe ANULADA —el porque se guarda como texto en la cita, no como estados
     * distintos— pero las dos viejas siguen en el catalogo desactivadas, y bastaria una fila sin
     * migrar para que una cita anulada volviera a contar como activa.
     */
    public static final List<String> CANCELADAS =
            List.of("ANULADA", "CANCELADA_PACIENTE", "CANCELADA_CLINICA");

    /**
     * El paciente no vino.
     *
     * Las dos con nombre largo son de antes de que la inasistencia se registrara con su propio
     * flujo; quedan desactivadas en el catalogo y se listan por el mismo motivo que arriba.
     */
    public static final List<String> INASISTENCIAS =
            List.of("NO_ASISTIO", "INASISTENCIA", "INASISTENCIA SIN");

    /**
     * Estados en los que la cita ya NO OCUPA su hora: ese hueco se puede volver a agendar.
     *
     * Las canceladas y las reprogramadas por lo evidente —esa cita ya no va a pasar—, y las
     * inasistencias porque el paciente no vino: la hora quedo libre de hecho, y guardarsela a
     * alguien que no aparecio es regalar un hueco que se puede vender. La cita no se borra, sigue
     * en su hora como rastro de que se reservo y no se uso; lo unico que cambia es que deja de
     * bloquear.
     *
     * Hoy coincide valor por valor con NO_SE_COBRAN, pero son dos preguntas distintas —"se le
     * puede cobrar" y "ocupa el hueco"— y un dia la respuesta puede separarse. Se construye
     * aparte a proposito para que ese dia se cambie una sola y no las dos sin querer.
     */
    public static final List<String> NO_OCUPAN_SU_HORA = java.util.stream.Stream
            .of(CANCELADAS, INASISTENCIAS, List.of("REPROGRAMADA"))
            .flatMap(List::stream).toList();

    /**
     * Estados en los que ya no se le puede COBRAR nada nuevo a la cita.
     *
     * Ojo con lo que NO esta aqui: ASISTIDA. Una sesion que se dio y no se pago es una deuda
     * legitima y tiene que poder cobrarse — sacarla de la lista de cobro seria perder plata.
     *
     * Suma a canceladas e inasistencias la REPROGRAMADA: su sesion y su dinero se fueron a la
     * cita nueva, y la vieja solo queda como rastro. Cobrarla seria cobrar dos veces.
     */
    public static final List<String> NO_SE_COBRAN = java.util.stream.Stream
            .of(CANCELADAS, INASISTENCIAS, List.of("REPROGRAMADA"))
            .flatMap(List::stream).toList();

    /**
     * Estados en los que la cita ya no es una sesion POR DAR, asi que no puede entrar en un
     * paquete.
     *
     * Es la de arriba mas ASISTIDA, y esa diferencia es el motivo de que sean dos listas y no
     * una: una sesion ya dada se puede cobrar pero no se puede meter en un paquete nuevo —
     * ocuparia una plaza de algo que todavia esta por ocurrir y descuadraria el contador de
     * atendidas del paquete desde el primer dia.
     */
    public static final List<String> YA_NO_ES_UNA_SESION_POR_DAR = java.util.stream.Stream
            .of(NO_SE_COBRAN, List.of("ASISTIDA"))
            .flatMap(List::stream).toList();

    /**
     * Estados en los que la sesion de un paquete YA SE GASTO: al paciente no se le debe otra.
     *
     * Son dos: la que se dio y la que el paciente perdio por no venir. Hasta el 11/12/2026 solo
     * contaba la primera, y por eso un paquete de 6 con 3 atendidas y 2 inasistencias decia
     * "3/6" cuando al paciente le quedaba UNA. La clinica lo confirmo ese dia: la inasistencia
     * se descuenta, se le haya cobrado la penalidad o no.
     *
     * Lo que NO gasta la sesion, y el motivo:
     *   - ANULADA: la cita no llego a ocurrir y su hueco vuelve al paquete.
     *   - REPROGRAMADA: la sesion se mudo a otra cita; la vieja solo queda de rastro. Contarla
     *     gastaria dos veces la misma sesion.
     *
     * Hay un caso mas que no gasta y que no se ve desde aqui, porque no depende del estado: la
     * inasistencia a la que se le DEVOLVIO el dinero. Ahi la sesion no se gasta, sale del
     * paquete — CitaService.elPaqueteDejaDeCobrarEsaSesion le baja el total. Contarla ademas
     * como gastada seria descontarla dos veces, y en produccion dejaba a dos paquetes con mas
     * sesiones usadas que sesiones. Quien cuenta (SesionRepository.contarSesionesUsadas) la
     * excluye mirando la atencion.
     */
    public static final List<String> GASTAN_LA_SESION = java.util.stream.Stream
            .of(INASISTENCIAS, List.of("ASISTIDA"))
            .flatMap(List::stream).toList();

    public static boolean yaNoEsUnaSesionPorDar(String estadoKey) {
        return estadoKey != null && YA_NO_ES_UNA_SESION_POR_DAR.contains(estadoKey.trim());
    }

    public static boolean noSeCobra(String estadoKey) {
        return estadoKey != null && NO_SE_COBRAN.contains(estadoKey.trim());
    }
}
