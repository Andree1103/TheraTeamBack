package com.therateam.therateam.service;

import com.therateam.therateam.model.Cita;
import com.therateam.therateam.model.Sesion;
import com.therateam.therateam.model.Tratamiento;
import com.therateam.therateam.repository.CatEstadoPagoCitaRepository;
import com.therateam.therateam.repository.CitaRepository;
import com.therateam.therateam.repository.SesionRepository;
import com.therateam.therateam.repository.TratamientoRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * Quién tiene cada sol de un paquete.
 *
 * Un paquete lleva su propio total_cobrado, y aparte cada cita lleva su monto_pagado. El reparto
 * se hace UNA VEZ, cuando entra la plata. Si después se le agrega una sesión al paquete —se anula
 * una cita y se crea otra en su lugar, se reprograma creando una nueva— esa sesión nace en cero y
 * nadie vuelve a repartir: el dinero de la sesión que reemplazó se queda contado en total_cobrado
 * pero ya no está en ninguna cita.
 *
 * Y entonces esa cita queda IMPOSIBLE de cobrar, porque PagoService cobra el menor entre lo que
 * debe el paquete (total - cobrado, que ya es cero) y lo que debe la cita. El menor es cero: no se
 * aplica nada y el dinero del paciente se va entero a saldo a favor, sin avisar. El mostrador ve
 * la cita en PARCIAL, cobra, la cita sigue en PARCIAL, y vuelve a intentarlo. A un paciente se le
 * cobraron S/ 37 que ya había pagado, en cinco intentos el mismo día.
 *
 * Esto vive en su propio bean y no dentro de PagoService por la transacción: cuando el cobro se
 * rechaza —justamente el caso de la cita incobrable— la excepción revierte todo lo que hubiera
 * hecho el método, y la corrección se perdería con ella. Desde aquí se puede pedir en una
 * transacción aparte, que sobrevive al rechazo.
 */
@Service
@RequiredArgsConstructor
public class RepartoPaqueteService {

    private final TratamientoRepository tratamientoRepository;
    private final SesionRepository sesionRepository;
    private final CitaRepository citaRepository;
    private final CatEstadoPagoCitaRepository catEstadoPagoCitaRepository;

    /** Reconciliar dentro de la transacción de quien llama. Para los puntos donde se crea o se
     *  reapunta una sesión: si esa operación se revierte, la corrección se revierte con ella. */
    @Transactional
    public void reconciliar(Long tratamientoId) {
        hacerReconciliacion(tratamientoId);
    }

    /**
     * Reconciliar en una transacción propia, que se confirma pase lo que pase con la de afuera.
     *
     * Es lo que hace falta antes de decidir un cobro: si resulta que no hay nada que cobrar, el
     * cobro se rechaza con una excepción, y la corrección tiene que quedarse igual — si no, la
     * cita seguiría descuadrada y el mostrador volvería a intentarlo mañana.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reconciliarAparte(Long tratamientoId) {
        hacerReconciliacion(tratamientoId);
    }

    /**
     * Calcula cuánto de lo cobrado no está posado en ninguna cita y lo reparte entre las que
     * están cortas, en orden de sesión.
     *
     * No inventa dinero ni lo mueve de paciente: solo pone donde corresponde lo que el paquete ya
     * tenía registrado como cobrado. total_cobrado no se toca — ese es el que está bien.
     *
     * No hace nada si las cuentas cuadran, así que se puede llamar cuantas veces haga falta. Si
     * las citas tuvieran MÁS de lo cobrado tampoco hace nada: quitarle dinero a una cita pagada
     * por una diferencia de origen desconocido sería peor que dejarla como está.
     *
     * Que sobre dinero después de repartir es normal y no es un error: un paquete de 10 sesiones
     * pagado por adelantado con solo 3 agendadas tiene 7 sesiones de plata esperando. Se queda
     * en el paquete hasta que esas citas existan.
     */
    private void hacerReconciliacion(Long tratamientoId) {
        if (tratamientoId == null) return;
        Tratamiento t = tratamientoRepository.findById(tratamientoId).orElse(null);
        if (t == null) return;

        BigDecimal precio = t.getPrecioPorSesion() != null ? t.getPrecioPorSesion() : BigDecimal.ZERO;
        if (precio.compareTo(BigDecimal.ZERO) <= 0) return;

        BigDecimal cobrado = t.getTotalCobrado() != null ? t.getTotalCobrado() : BigDecimal.ZERO;
        BigDecimal enCitas = BigDecimal.ZERO;
        for (Sesion s : sesionRepository.findByTratamientoIdWithCita(tratamientoId)) {
            Cita c = s.getCitaActiva();
            if (c != null && c.getMontoPagado() != null) enCitas = enCitas.add(c.getMontoPagado());
        }

        BigDecimal sinRepartir = cobrado.subtract(enCitas);
        if (sinRepartir.compareTo(BigDecimal.ZERO) <= 0) return;

        repartir(tratamientoId, sinRepartir, precio);
    }

    /**
     * Reparte `monto` entre las sesiones del paquete en orden de número, completando primero las
     * que ya tenían algo pagado y avanzando hasta que se acabe el dinero — así un adelanto de
     * S/100 con sesiones de S/57 deja la 1ra PAGADA y la 2da PARCIAL (43/57).
     */
    @Transactional
    public void repartir(Long tratamientoId, BigDecimal monto, BigDecimal precio) {
        if (precio.compareTo(BigDecimal.ZERO) <= 0) return;
        BigDecimal restante = monto;
        for (Sesion s : sesionRepository.findByTratamientoIdWithCita(tratamientoId)) {
            if (restante.compareTo(BigDecimal.ZERO) <= 0) break;
            Cita cita = s.getCitaActiva();
            if (cita == null) continue;
            BigDecimal precioCita = cita.getPrecio() != null && cita.getPrecio().compareTo(BigDecimal.ZERO) > 0
                    ? cita.getPrecio() : precio;
            BigDecimal pagadoActual = cita.getMontoPagado() != null ? cita.getMontoPagado() : BigDecimal.ZERO;
            if (pagadoActual.compareTo(precioCita) >= 0) continue; // ya está completa
            BigDecimal aAplicar = restante.min(precioCita.subtract(pagadoActual));
            BigDecimal pagadoNuevo = pagadoActual.add(aAplicar);
            cita.setMontoPagado(pagadoNuevo);
            cita.setEstadoPago(catEstadoPagoCitaRepository.findByKey(
                    estadoPagoPorMonto(pagadoNuevo, precioCita, cita)).orElse(null));
            citaRepository.save(cita);
            restante = restante.subtract(aAplicar);
        }
    }

    /** Mismo criterio que PagoService: A CREDITO no vuelve a SIN_PAGO, se debe a propósito. */
    private String estadoPagoPorMonto(BigDecimal montoPagado, BigDecimal precio, Cita cita) {
        if (montoPagado.compareTo(precio) >= 0) return "PAGADA";
        if (montoPagado.compareTo(BigDecimal.ZERO) > 0) return "PARCIAL";
        return cita != null && cita.getCuentaCredito() != null ? "A_CREDITO" : "SIN_PAGO";
    }
}
