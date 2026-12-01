package com.therateam.therateam.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

@Data
@AllArgsConstructor
public class LoginResponse {
    private String token;
    private Long id;
    private String nombre;
    private String apellido;
    private String email;
    private String rol;
    private List<String> modulos;
    private List<PermisoDTO> permisos;
    private Long terapeutaId;
    private boolean citasSoloPropias;
    private boolean citasPuedeCrear;
    /** Viene del ROL: si es false, el front no muestra los botones de "Exportar Excel". */
    private boolean puedeExportar;
    /** Viene del ROL: si es false, el front no muestra el boton "Corregir" en Atenciones. */
    private boolean puedeCorregirAtencion;
    /** Viene del ROL: si es false, la pantalla de Caja no muestra el saldo inicial. */
    private boolean puedeVerSaldoInicial;
    /** Viene del ROL: si es false, la pantalla de Caja no ofrece la pestaña "Mes". */
    private boolean puedeVerIngresosMes;
    /** Viene del ROL: si es false, no se puede cambiar la hora de corte de la caja. */
    private boolean puedeEditarHoraCorte;
    /** Viene del ROL: si es false, el front no ofrece marcar que paso con una cita. */
    private boolean puedeMarcarCita;
    /** Viene del ROL: si es false, el front no ofrece la opcion "a credito" al crear una cita,
     *  un lote masivo o un paquete, ni deja administrar las cuentas de credito. */
    private boolean puedeDarCredito;
}
