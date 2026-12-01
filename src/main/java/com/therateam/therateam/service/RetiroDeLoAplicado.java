package com.therateam.therateam.service;

import com.therateam.therateam.model.Pago;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Quitarle a unos cobros el dinero que ya no cubren, y decir cuanto de eso lo habia puesto el
 * paciente.
 *
 * Es la regla sola, sin base de datos: recibe los pagos, los modifica y devuelve el respaldo.
 * Quien la llama es {@link PagoService#retirarDeLoAplicado}, que ademas los guarda. Esta aparte
 * para que se pueda probar directamente y para que no haya dos copias de la misma cuenta — tener
 * cinco copias de "retirar dinero" repartidas por dos servicios es lo que produjo el fallo que
 * esto viene a cerrar.
 *
 * {@code monto_aplicado} es cuanto de un pago SIGUE cubriendo deuda ahora mismo, no cuanto
 * cubrio el dia del cobro. Esa es la unica lectura con la que la suma de los pagos se puede
 * comparar contra lo que dicen la cita y el paquete.
 */
final class RetiroDeLoAplicado {

    private RetiroDeLoAplicado() {}

    /**
     * Retira {@code monto} de lo que estos pagos declaran aplicado.
     *
     * Del mas reciente hacia atras, que es de donde sobra. Se saltan las devoluciones —nacen con
     * monto_aplicado en 0: son la constancia de que el dinero salio, no un cobro— y las ventas de
     * producto (es_adicional), que no son deuda de terapia.
     *
     * @param vuelveComoCredito si lo retirado se queda a favor del paciente. Entonces el pago lo
     *        declara en saldo_generado, y solo por la parte respaldada: subirlo por dinero que el
     *        paciente nunca puso haria que borrar el pago despues le restara del saldo real un
     *        credito que nunca tuvo (ver PagoService.efectoSobreElSaldo).
     * @return cuanto de lo retirado estaba respaldado por dinero suyo: el efectivo que entro con
     *         ese cobro mas el credito propio que el cobro le consumio.
     */
    static BigDecimal retirar(List<Pago> pagos, BigDecimal monto, boolean vuelveComoCredito) {
        BigDecimal conRespaldo = BigDecimal.ZERO;
        if (pagos == null || monto == null || monto.compareTo(BigDecimal.ZERO) <= 0) return conRespaldo;

        List<Pago> ordenados = new ArrayList<>(pagos);
        ordenados.sort(Comparator.comparing(Pago::getId,
                Comparator.nullsLast(Comparator.naturalOrder())).reversed());

        BigDecimal porRetirar = monto;
        for (Pago pg : ordenados) {
            if (porRetirar.compareTo(BigDecimal.ZERO) <= 0) break;
            if (Boolean.TRUE.equals(pg.getEsDevolucion()) || Boolean.TRUE.equals(pg.getEsAdicional())) continue;

            BigDecimal aplicado = pg.getMontoAplicado() != null ? pg.getMontoAplicado() : BigDecimal.ZERO;
            BigDecimal quita = aplicado.min(porRetirar);
            if (quita.compareTo(BigDecimal.ZERO) <= 0) continue;

            BigDecimal recibido = pg.getMontoRecibido() != null ? pg.getMontoRecibido() : BigDecimal.ZERO;
            BigDecimal previo   = pg.getSaldoPrevio() != null ? pg.getSaldoPrevio() : BigDecimal.ZERO;
            BigDecimal generado = pg.getSaldoGenerado() != null ? pg.getSaldoGenerado() : BigDecimal.ZERO;
            // Lo que de verdad habia detras de lo que este pago aplico: el dinero que entro mas
            // el credito suyo que consumio.
            BigDecimal respaldoDelPago = recibido.add(previo.subtract(generado).max(BigDecimal.ZERO));
            BigDecimal respaldado = quita.min(respaldoDelPago);
            conRespaldo = conRespaldo.add(respaldado);

            pg.setMontoAplicado(aplicado.subtract(quita));
            if (vuelveComoCredito && respaldado.compareTo(BigDecimal.ZERO) > 0) {
                pg.setSaldoGenerado(generado.add(respaldado));
            }
            porRetirar = porRetirar.subtract(quita);
        }
        return conRespaldo;
    }

    /** Los pagos que {@link #retirar} de verdad tocaria, para poder guardarlos. */
    static boolean loToca(Pago pg) {
        return !Boolean.TRUE.equals(pg.getEsDevolucion()) && !Boolean.TRUE.equals(pg.getEsAdicional());
    }
}
