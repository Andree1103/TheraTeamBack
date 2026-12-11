package com.therateam.therateam.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
public class TratamientoDTO {

    private Long id;
    private String nombre;

    // Paciente
    private Long pacienteId;
    private String pacienteNombre;
    private String pacienteApellido;
    private String pacienteDni;
    private String pacienteTelefono;

    // Terapeuta
    private Long terapeutaId;
    private String terapeutaNombre;

    // Tipo terapia
    private String tipoTerapiaKey;
    private String tipoTerapiaNombre;

    // Estado
    private String estadoKey;
    private String estadoNombre;
    private String estadoColor;

    // Sesiones y financiero
    private Integer totalSesiones;

    /**
     * Sesiones que el paquete ya gasto: las atendidas MAS las que el paciente perdio por no
     * venir. Hasta el 11/12/2026 se llamaba sesionesAtendidas y solo contaba las primeras — ver
     * {@link com.therateam.therateam.model.Tratamiento#sesionesUsadas}.
     */
    private Integer sesionesUsadas;
    private Integer sesionesPendientes;

    /**
     * Citas de este paquete, contadas de verdad — no es lo mismo que las sesiones.
     *
     * Una sesion puede no tener cita agendada todavia, y una reprogramada deja dos citas sobre
     * la misma sesion. Al exportar paquetes hacia falta saber cuantas citas hubo, cuantas se
     * atendieron y a cuantas no vino el paciente, que es lo que mide si el paquete se esta
     * consumiendo o se esta perdiendo.
     */
    private Integer citasTotal;
    private Integer citasAtendidas;
    private Integer citasNoAsistidas;

    /**
     * Citas del paquete que ya tienen dinero encima y todavia no se han usado.
     *
     * Un paquete se cobra por adelantado, asi que sus citas nacen pagadas y se van gastando.
     * Esta columna es la que se pedia al exportar: cuantas sesiones pagadas le quedan al
     * paciente por recibir — ni atendidas, ni anuladas, ni inasistencias, ni reprogramadas.
     */
    private Integer citasPagadasSinUsar;

    /**
     * Sesiones del paquete que todavia no tienen cita en el calendario.
     *
     * Es totalSesiones menos las sesiones con cita. Se publica porque hasta ahora un paquete que
     * nacia corto —una fecha que chocaba con otra cita del paciente y se perdia con un aviso de
     * segundos— seguia diciendo que era de N sesiones sin una sola señal de que le faltaban.
     */
    private Integer sesionesSinAgendar;
    private BigDecimal montoTotal;
    private BigDecimal precioPorSesion;
    private BigDecimal totalCobrado;
    private BigDecimal saldoAFavor;

    private LocalDate fechaInicio;

    /**
     * Cuando se le pago por ultima vez a este paquete. Null si todavia no ha entrado nada.
     *
     * No sale de la proyeccion sino de una consulta aparte (ver TratamientoService): la de
     * paquetes ya trae lo suyo y colgarle una subconsulta correlacionada la frenaria en todas
     * las pantallas por un dato que solo se ensena en la ficha.
     *
     * Cuenta como pago tanto el efectivo como lo pagado con el saldo a favor del paciente: ese
     * saldo es dinero que el puso antes. No cuentan las devoluciones, que son dinero saliendo.
     */
    private LocalDateTime fechaUltimoPago;

    private String notas;
    private LocalDateTime createdAt;
    private String usuarioCreacionNombre;

    /** Constructor usado por la proyección JPQL (SELECT new ...) — el orden debe calzar con la query. */
    public TratamientoDTO(Long id, String nombre,
                           Long pacienteId, String pacienteNombre, String pacienteApellido,
                           String pacienteDni, String pacienteTelefono,
                           Long terapeutaId, String terapeutaNombre,
                           String tipoTerapiaKey, String tipoTerapiaNombre,
                           String estadoKey, String estadoNombre, String estadoColor,
                           Integer totalSesiones, Integer sesionesUsadas, Integer sesionesPendientes,
                           BigDecimal montoTotal, BigDecimal precioPorSesion,
                           BigDecimal totalCobrado, BigDecimal saldoAFavor,
                           LocalDate fechaInicio, String notas, LocalDateTime createdAt,
                           String usuarioCreacionNombre) {
        this.id = id;
        this.nombre = nombre;
        this.pacienteId = pacienteId;
        this.pacienteNombre = pacienteNombre;
        this.pacienteApellido = pacienteApellido;
        this.pacienteDni = pacienteDni;
        this.pacienteTelefono = pacienteTelefono;
        this.terapeutaId = terapeutaId;
        this.terapeutaNombre = terapeutaNombre;
        this.tipoTerapiaKey = tipoTerapiaKey;
        this.tipoTerapiaNombre = tipoTerapiaNombre;
        this.estadoKey = estadoKey;
        this.estadoNombre = estadoNombre;
        this.estadoColor = estadoColor;
        this.totalSesiones = totalSesiones;
        this.sesionesUsadas = sesionesUsadas;
        this.sesionesPendientes = sesionesPendientes;
        this.montoTotal = montoTotal;
        this.precioPorSesion = precioPorSesion;
        this.totalCobrado = totalCobrado;
        this.saldoAFavor = saldoAFavor;
        this.fechaInicio = fechaInicio;
        this.notas = notas;
        this.createdAt = createdAt;
        this.usuarioCreacionNombre = usuarioCreacionNombre;
    }
}
