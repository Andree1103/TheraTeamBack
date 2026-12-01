package com.therateam.therateam.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Lo que entró en un mes entero, sin arqueo.
 *
 * A propósito NO trae saldo inicial, saldo final, egresos ni devoluciones: esto responde
 * "¿cuánto se cobró este mes?", no "¿cuánto hay en el cajón?". El arqueo es del turno y se hace
 * contra lo que se puede contar; mezclar aquí un acumulado del negocio convertiría una cifra de
 * gestión en otra pantalla de cierre, que ya existe.
 *
 * Reusa los mismos cortes que el resumen del turno —por método de pago y por concepto— porque
 * son las dos preguntas que ya se hacen a diario, y porque salen de la misma función: si un día
 * cambia cómo se reparte un cobro, cambia en los dos sitios a la vez.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CajaResumenMesDTO {

    private int anio;
    /** 1-12. */
    private int mes;
    /** Primer y último día contados, para que la pantalla no tenga que calcularlos. */
    private LocalDate desde;
    private LocalDate hasta;

    private List<CajaResumenDTO.IngresoMetodo> ingresosPorMetodo;
    /** El mismo dinero por concepto. Suma exactamente lo mismo que la lista de arriba. */
    private List<CajaResumenDTO.IngresoConcepto> ingresosPorConcepto;
    private BigDecimal totalIngresos;

    /**
     * Cobrado con un método marcado como "no es dinero en caja" (ej. "Sin pago").
     *
     * Va aparte y NO entra en totalIngresos, igual que en el turno: de eso no entró nada. Se
     * manda porque la pregunta "¿y lo que registré sin cobrar?" tiene que tener respuesta en la
     * misma pantalla donde se mira el mes.
     */
    private List<CajaResumenDTO.IngresoMetodo> ingresosFueraDeCaja;
    private BigDecimal totalFueraDeCaja;
}
