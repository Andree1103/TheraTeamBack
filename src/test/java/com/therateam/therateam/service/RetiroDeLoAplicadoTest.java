package com.therateam.therateam.service;

import com.therateam.therateam.model.Pago;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Un cobro no puede seguir diciendo que cubre un dinero que ya se devolvio.
 *
 * Es el fallo que marcaba 28 paquetes en produccion por S/ 4.118. Cuatro caminos distintos
 * bajaban el total cobrado del paquete —devolver el pago, dejarlo a favor, y las dos ramas de
 * anular una sesion— y ninguno bajaba el monto_aplicado del cobro que habia puesto ese dinero.
 * La suma de los pagos se quedaba arriba, el reconciliador veia una diferencia que no existia, y
 * «Corregir» habria vuelto a subir el total del paquete: cobrandole otra vez al paciente
 * sesiones que ya le fueron reembolsadas.
 *
 * La fila de devolucion no tapaba el agujero: nace con monto_aplicado en 0 —es la constancia de
 * que el dinero salio, no un cobro—, asi que la resta que hacia el reconciliador con ella
 * restaba cero. En la base las 151 devoluciones tienen 0.
 *
 * El invariante que esto protege: la suma de monto_aplicado de los pagos es lo que dicen la cita
 * y el paquete. Por eso casi todas las pruebas de aqui terminan comprobando la suma.
 */
class RetiroDeLoAplicadoTest {

    /** Un cobro corriente: entro dinero y cubrio deuda. */
    private Pago cobro(long id, String recibido, String aplicado) {
        Pago p = new Pago();
        p.setId(id);
        p.setMontoRecibido(new BigDecimal(recibido));
        p.setMontoAplicado(new BigDecimal(aplicado));
        p.setSaldoPrevio(BigDecimal.ZERO);
        p.setSaldoGenerado(BigDecimal.ZERO);
        return p;
    }

    private BigDecimal sumaAplicada(List<Pago> pagos) {
        return pagos.stream()
                .map(p -> p.getMontoAplicado() != null ? p.getMontoAplicado() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void retirar_baja_lo_aplicado_y_lo_deja_a_favor_cuando_vuelve_como_credito() {
        Pago p = cobro(1L, "100", "100");

        BigDecimal respaldo = RetiroDeLoAplicado.retirar(List.of(p), new BigDecimal("40"), true);

        assertThat(p.getMontoAplicado()).isEqualByComparingTo("60");
        assertThat(p.getSaldoGenerado()).isEqualByComparingTo("40");
        assertThat(respaldo).isEqualByComparingTo("40");
        // Lo que entro por caja no cambia: el dinero entro de verdad y el arqueo de ese dia no
        // se reescribe. Lo que cambia es cuanta deuda sigue cubriendo.
        assertThat(p.getMontoRecibido()).isEqualByComparingTo("100");
    }

    @Test
    void si_el_dinero_sale_por_el_mostrador_el_saldo_generado_no_se_mueve() {
        Pago p = cobro(1L, "100", "100");

        BigDecimal respaldo = RetiroDeLoAplicado.retirar(List.of(p), new BigDecimal("100"), false);

        assertThat(p.getMontoAplicado()).isEqualByComparingTo("0");
        assertThat(p.getSaldoGenerado()).isEqualByComparingTo("0");
        // El respaldo se informa igual: el que llama decide si lo usa. Al devolver en mano no
        // hay credito, pero la cifra es la misma pregunta —cuanto puso el paciente.
        assertThat(respaldo).isEqualByComparingTo("100");
    }

    @Test
    void sin_dinero_detras_no_se_le_reconoce_credito() {
        // Un cobro con "Sin pago" o "Paquete": deja constancia de lo que cubre, pero no entro
        // nada. Devolverlo como credito seria regalarle al paciente un dinero que nunca puso.
        Pago constancia = cobro(1L, "0", "50");

        BigDecimal respaldo = RetiroDeLoAplicado.retirar(List.of(constancia), new BigDecimal("50"), true);

        assertThat(constancia.getMontoAplicado()).isEqualByComparingTo("0");
        assertThat(constancia.getSaldoGenerado()).isEqualByComparingTo("0");
        assertThat(respaldo).isEqualByComparingTo("0");
    }

    @Test
    void el_credito_propio_que_el_cobro_consumio_tambien_respalda() {
        // Cobro de 235 pagado con 45 en efectivo y 190 del saldo del paciente: el saldo bajo de
        // 190 a 0. Los 235 son suyos enteros, no solo los 45 que vio la caja.
        Pago p = cobro(1L, "45", "235");
        p.setSaldoPrevio(new BigDecimal("190"));
        p.setSaldoGenerado(BigDecimal.ZERO);

        BigDecimal respaldo = RetiroDeLoAplicado.retirar(List.of(p), new BigDecimal("235"), true);

        assertThat(respaldo).isEqualByComparingTo("235");
        assertThat(p.getMontoAplicado()).isEqualByComparingTo("0");
    }

    @Test
    void se_retira_del_cobro_mas_reciente_hacia_atras() {
        // El dinero que sobra lo dejo el ultimo cobro, no el primero.
        Pago viejo = cobro(1L, "100", "100");
        Pago nuevo = cobro(2L, "60", "60");

        RetiroDeLoAplicado.retirar(List.of(viejo, nuevo), new BigDecimal("80"), true);

        assertThat(nuevo.getMontoAplicado()).isEqualByComparingTo("0");
        assertThat(viejo.getMontoAplicado()).isEqualByComparingTo("80");
        assertThat(sumaAplicada(List.of(viejo, nuevo))).isEqualByComparingTo("80");  // 160 - 80
    }

    @Test
    void no_toca_las_devoluciones_ni_las_ventas_de_producto() {
        // La devolucion es la constancia de que el dinero salio; la venta de producto no es
        // deuda de terapia. Retirar de ellas seria descontar dos veces o descontar lo que no es.
        Pago devolucion = cobro(2L, "50", "0");
        devolucion.setEsDevolucion(true);
        Pago venta = cobro(3L, "25", "25");
        venta.setEsAdicional(true);
        Pago elCobro = cobro(1L, "50", "50");

        BigDecimal respaldo = RetiroDeLoAplicado.retirar(List.of(devolucion, venta, elCobro),
                new BigDecimal("50"), true);

        assertThat(elCobro.getMontoAplicado()).isEqualByComparingTo("0");
        assertThat(venta.getMontoAplicado()).isEqualByComparingTo("25");
        assertThat(devolucion.getMontoAplicado()).isEqualByComparingTo("0");
        assertThat(respaldo).isEqualByComparingTo("50");
    }

    @Test
    void nunca_retira_mas_de_lo_que_hay_aplicado() {
        Pago p = cobro(1L, "30", "30");

        RetiroDeLoAplicado.retirar(List.of(p), new BigDecimal("500"), true);

        assertThat(p.getMontoAplicado()).isEqualByComparingTo("0");
        assertThat(p.getMontoAplicado()).isGreaterThanOrEqualTo(BigDecimal.ZERO);
        assertThat(p.getSaldoGenerado()).isEqualByComparingTo("30");
    }

    @Test
    void retirar_cero_o_sin_pagos_no_hace_nada() {
        Pago p = cobro(1L, "30", "30");

        assertThat(RetiroDeLoAplicado.retirar(List.of(p), BigDecimal.ZERO, true)).isEqualByComparingTo("0");
        assertThat(RetiroDeLoAplicado.retirar(List.of(p), null, true)).isEqualByComparingTo("0");
        assertThat(RetiroDeLoAplicado.retirar(null, new BigDecimal("10"), true)).isEqualByComparingTo("0");
        assertThat(RetiroDeLoAplicado.retirar(List.of(), new BigDecimal("10"), true)).isEqualByComparingTo("0");
        assertThat(p.getMontoAplicado()).isEqualByComparingTo("30");
    }

    /**
     * El invariante, dicho entero: lo que se le quita al paquete es exactamente lo que baja la
     * suma de sus cobros. Mientras esto se cumpla, CuadreService no puede marcar el paquete ni
     * ofrecer «corregirlo» hacia arriba.
     */
    @Test
    void la_suma_de_lo_aplicado_baja_exactamente_lo_retirado() {
        List<Pago> delPaquete = List.of(cobro(1L, "200", "200"), cobro(2L, "150", "150"),
                                        cobro(3L, "50", "50"));
        BigDecimal totalCobrado = sumaAplicada(delPaquete);
        assertThat(totalCobrado).isEqualByComparingTo("400");

        BigDecimal retirado = new BigDecimal("175");
        RetiroDeLoAplicado.retirar(delPaquete, retirado, true);

        assertThat(sumaAplicada(delPaquete)).isEqualByComparingTo(totalCobrado.subtract(retirado));
    }
}
