package com.therateam.therateam.controller;

import org.springframework.security.access.prepost.PreAuthorize;

import com.therateam.therateam.dto.CajaResumenDTO;
import com.therateam.therateam.dto.CajaResumenMesDTO;
import com.therateam.therateam.dto.CerrarCajaRequest;
import com.therateam.therateam.model.CierreCaja;
import com.therateam.therateam.service.CajaService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/caja")
@RequiredArgsConstructor
public class CajaController {

    private final CajaService service;

    /**
     * GET /api/caja/resumen-rango?desde=2026-10-01&hasta=2026-10-07
     *
     * Para exportar varios dias de una vez. Devuelve un resumen por dia y turno, saltandose los
     * turnos sin movimiento.
     */
    @GetMapping("/resumen-rango")
    public java.util.List<CajaResumenDTO> resumenRango(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate desde,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate hasta) {
        return service.resumenRango(desde, hasta);
    }

    /** GET /api/caja/resumen?fecha=2026-07-21&turno=1 */
    @GetMapping("/resumen")
    public CajaResumenDTO resumen(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fecha,
                                   @RequestParam(required = false) Integer turno) {
        return service.resumenDia(fecha, turno);
    }

    /**
     * GET /api/caja/resumen-mes?anio=2026&mes=11 — lo cobrado en el mes, sin arqueo.
     *
     * Permiso propio, no el "ver" del módulo: quien cierra un turno necesita ver su turno, y
     * el total del mes es una cifra de dirección. Se concede por rol desde Seguridad > Roles,
     * igual que ver el saldo inicial.
     *
     * Se comprueba aquí y no solo escondiendo la pestaña: ocultar un botón no protege un
     * endpoint que cualquiera puede llamar con el token que ya tiene.
     */
    @PreAuthorize("hasAuthority('PUEDE_VER_INGRESOS_MES')")
    @GetMapping("/resumen-mes")
    public CajaResumenMesDTO resumenMes(@RequestParam(required = false) Integer anio,
                                        @RequestParam(required = false) Integer mes) {
        return service.resumenMes(anio, mes);
    }

    @PreAuthorize("hasAuthority('MODULO_CAJA_CREAR')")
    @PostMapping("/cerrar")
    public CajaResumenDTO cerrar(@RequestBody CerrarCajaRequest req) {
        return service.cerrarDia(req);
    }

    /** GET /api/caja/historial?desde=2026-07-01&hasta=2026-07-21 */
    @GetMapping("/historial")
    public List<CierreCaja> historial(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate desde,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate hasta) {
        return service.historial(desde, hasta);
    }

    /** GET /api/caja/hora-corte — hora (HH:mm) que separa el turno 1 del turno 2. */
    @GetMapping("/hora-corte")
    public java.util.Map<String, String> horaCorte() {
        return java.util.Map.of("horaCorte", service.horaCorte().toString());
    }

    /**
     * Permiso propio, no el "editar" del modulo: cambiar esta hora no es operar la caja del
     * dia, es mover la linea que la parte en dos — y eso recalcula que entro en cada turno,
     * incluidos los que ya estan cerrados.
     */
    @PreAuthorize("hasAuthority('PUEDE_EDITAR_HORA_CORTE')")
    @PutMapping("/hora-corte")
    public java.util.Map<String, String> actualizarHoraCorte(@RequestBody java.util.Map<String, String> body) {
        return java.util.Map.of("horaCorte", service.actualizarHoraCorte(body.get("horaCorte")));
    }
}
