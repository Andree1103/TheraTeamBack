package com.therateam.therateam.model;

import com.therateam.therateam.config.SecurityUtils;
import jakarta.persistence.*;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "tratamientos")
@Data @NoArgsConstructor @AllArgsConstructor
public class Tratamiento {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull(message = "El paciente es obligatorio")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "paciente_id")
    private Paciente paciente;

    @NotNull(message = "El terapeuta es obligatorio")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "terapeuta_id")
    private Terapeuta terapeuta;

    @NotNull(message = "El tipo de terapia es obligatorio")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "tipo_terapia_id")
    private TipoTerapia tipoTerapia;

    @NotBlank(message = "El nombre del paquete es obligatorio")
    private String nombre;
    /**
     * Cero es un valor válido aquí: al anular un paquete se queda sin sesiones por dar, y el
     * monto total —que se calcula multiplicando por el precio— tiene que bajar con él. Que un
     * paquete NUEVO traiga al menos una se exige en TratamientoService, que es el único sitio
     * que sabe si está naciendo o si lo están cerrando.
     */
    @NotNull(message = "El total de sesiones es obligatorio")
    @Min(value = 0, message = "El total de sesiones no puede ser negativo")
    private Integer totalSesiones;
    @NotNull(message = "El precio por sesión es obligatorio")
    @DecimalMin(value = "0.0", inclusive = false, message = "El precio por sesión debe ser mayor a 0")
    private BigDecimal precioPorSesion;

    // GENERATED ALWAYS AS — solo lectura
    @Column(insertable = false, updatable = false)
    private BigDecimal montoTotal;

    @NotNull(message = "El estado es obligatorio")
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "estado_id")
    private CatEstadoTratamiento estado;

    /**
     * Sesiones del paquete que ya se gastaron: las que se dieron y las que el paciente perdio
     * por no venir. Ver {@link EstadosDeCita#GASTAN_LA_SESION}.
     *
     * LA COLUMNA SE LLAMA sesiones_atendidas Y NO SE PUEDE RENOMBRAR SIN PARAR EL SERVICIO: el
     * despliegue aplica las migraciones con el backend viejo todavia en pie (ver deploy.sh), asi
     * que solo admite cambios aditivos. El nombre de aqui si dice la verdad; la columna lleva un
     * COMMENT que avisa de lo mismo.
     *
     * LA MANTIENE LA BASE, no este codigo: el trigger tg_sesiones_usadas la recalcula cada vez
     * que cambia una cita, una sesion o una atencion. Por eso es de solo lectura, igual que
     * montoTotal y sesionesPendientes, que tambien las calcula la base.
     *
     * Antes la llevaba Java a mano, sumando y restando de uno en uno en tres sitios distintos
     * (registrar atencion, borrarla y sacar la cita de ASISTIDA). Dos consecuencias: cualquier
     * camino nuevo que se olvidara del paso descuadraba el contador en silencio —en produccion
     * ya habia un paquete asi— y, sobre todo, ninguno de los tres sabia nada de las
     * inasistencias, que era el fallo de fondo.
     *
     * Si se lee en memoria justo despues de tocar una cita, el valor puede estar viejo: la base
     * ya lo cambio y la entidad cargada no se entero. Quien necesite el numero al dia en mitad
     * de una operacion usa SesionRepository.contarSesionesUsadas, que pregunta de nuevo.
     */
    @Column(name = "sesiones_atendidas", insertable = false, updatable = false)
    private Integer sesionesUsadas;

    // GENERATED ALWAYS AS — solo lectura
    @Column(name = "sesiones_pendientes", insertable = false, updatable = false)
    private Integer sesionesPendientes;

    private BigDecimal totalCobrado;

    @Column(name = "saldo_a_favor")
    private BigDecimal saldoAFavor;

    /**
     * La cuenta que responde por este paquete cuando se vendió sin cobrarlo. Null = paquete normal.
     *
     * EL CRÉDITO DE UN PAQUETE VA AQUÍ, no en sus citas. Es donde vive su dinero: la deuda del
     * paquete es montoTotal - totalCobrado, y es contra el tratamiento que se cobra. Una cita de
     * paquete lleva precio y montoPagado propios, así que si el crédito se pudiera poner en las
     * dos puntas la deuda de la cuenta sumaría dos veces el mismo paquete — por eso la base lo
     * impide (ck_citas_credito_solo_sueltas).
     *
     * Lo que debe es el paquete, no cada una de sus sesiones.
     *
     * Igual que en {@link Cita}, la base garantiza que la cuenta cubra a este paciente con una FK
     * compuesta sobre (paciente_id, cuenta_credito_id).
     */
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "cuenta_credito_id")
    private CuentaCredito cuentaCredito;

    private LocalDate fechaInicio;
    private String notas;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Column(name = "idusuario_creacion", updatable = false)
    private Long usuarioCreacionId;
    @Column(name = "idusuario_modificacion")
    private Long usuarioModificacionId;

    @PrePersist
    void onCreate() {
        createdAt = LocalDateTime.now(); updatedAt = LocalDateTime.now();
        // sesionesUsadas no se toca: la columna nace en 0 por defecto y la lleva la base.
        if (totalCobrado == null) totalCobrado = BigDecimal.ZERO;
        if (saldoAFavor == null) saldoAFavor = BigDecimal.ZERO;
        usuarioCreacionId = SecurityUtils.currentUserId();
        usuarioModificacionId = usuarioCreacionId;
    }
    @PreUpdate
    void onUpdate() { updatedAt = LocalDateTime.now(); usuarioModificacionId = SecurityUtils.currentUserId(); }
}
