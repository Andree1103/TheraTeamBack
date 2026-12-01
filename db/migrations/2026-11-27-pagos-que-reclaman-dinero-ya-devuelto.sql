-- Pone al dia los cobros que siguen diciendo que cubren un dinero que ya se devolvio.
--
-- NO MUEVE UN SOLO SOL. No toca pacientes.saldo_a_favor, ni tratamientos.total_cobrado, ni
-- citas.monto_pagado, ni la caja, ni el libro. Solo corrige lo que los pagos DICEN sobre si
-- mismos. Ningun paciente paga ni cobra nada por esto.
--
-- QUE PASO
--
-- monto_aplicado de un pago es cuanto de ese pago SIGUE cubriendo deuda. Cuatro caminos bajaban
-- lo cobrado de un paquete o de una cita sin bajarlo:
--
--   PagoService.devolver                      devolver el dinero en mano
--   PagoService.revertirComoSaldoAFavor       dejarlo a favor del paciente
--   CitaService.revertirDinero (rama DINERO)  anular una sesion de paquete devolviendo
--   CitaService.revertirDinero (rama CREDITO) anular una sesion de paquete dejandolo a favor
--
-- El dinero volvio al paciente de verdad —en efectivo o como credito— y el total del paquete
-- bajo como debia. Lo que quedo mal es el cobro, que sigue declarando que aplica un importe que
-- ya no cubre nada.
--
-- Parecia contemplado y no lo estaba: la fila de devolucion que se graba al devolver nace con
-- monto_aplicado en 0 —es la constancia de que el dinero salio, no un cobro—, y CuadreService
-- la restaba. Restar cero. En la base de produccion las 151 devoluciones tienen 0.
--
-- POR QUE IMPORTA SI NO FALTA DINERO
--
-- Porque CuadreService compara total_cobrado contra la suma de monto_aplicado de los pagos, y
-- OFRECE CORREGIRLO escribiendo la suma encima. Con los pagos sin poner al dia, "Corregir"
-- SUBIRIA el total cobrado de esos paquetes: les devolveria un dinero que el paciente ya tiene
-- en la mano, y esas sesiones volverian a figurar como cobradas. Es la unica forma de que este
-- desfase mueva plata, y esta migracion es lo que la cierra.
--
-- En produccion son 28 paquetes y S/ 4.118 de reclamo falso (GET /api/cuadre, 27/11/2026).
--
-- EL CODIGO YA NO LO PERMITE
--
-- Los cuatro caminos pasan ahora por PagoService.retirarDeLoAplicado, que baja el monto_aplicado
-- del cobro que puso el dinero. Comprobado con la bateria db/pruebas-dinero.sh contra una copia
-- real: sus 76 escenarios dejaron 0 paquetes descuadrados, cuando la misma bateria con el codigo
-- viejo habia dejado 24.
--
-- QUE SE TOCA
--
-- Solo los paquetes donde la suma de los pagos SUPERA el total cobrado y la diferencia esta
-- explicada por retiros que de verdad ocurrieron: lo devuelto en efectivo (filas es_devolucion)
-- mas lo liberado a favor (asientos ANULACION, linea DEUDA_LIBERA). Si la diferencia no cuadra
-- con eso, el paquete NO se toca: sera otra cosa y merece mirarse a mano.
--
-- Tampoco se tocan los que van al reves (total_cobrado por ENCIMA de sus pagos). Eso no lo
-- produce este fallo, y bajarles los pagos lo empeoraria.
--
-- Se baja del cobro mas reciente hacia atras, que es el criterio del codigo. No se tocan las
-- devoluciones (no aplican nada) ni las ventas de producto (es_adicional).
--
-- saldo_generado no se sube aqui aunque el dinero volviera como credito: el credito ya esta en
-- pacientes.saldo_a_favor y en saldo_movimientos, que es donde el sistema lo lee. Subirlo ahora
-- cambiaria el efecto que PagoService.revertir atribuye a estos pagos si alguien los borrara
-- despues, y eso si moveria dinero. Lo que esta migracion arregla es el reclamo, nada mas.

BEGIN;

-- Los paquetes afectados y cuanto sobra en sus pagos.
CREATE TEMP TABLE _desfase ON COMMIT DROP AS
SELECT t.id AS tratamiento_id,
       COALESCE(t.total_cobrado,0)        AS total_cobrado,
       x.aplicado                          AS suma_pagos,
       (x.aplicado - COALESCE(t.total_cobrado,0)) AS sobra,
       (dv.efectivo + lb.a_favor)          AS retirado_de_verdad
FROM tratamientos t
CROSS JOIN LATERAL (
  SELECT COALESCE(sum(pg.monto_aplicado),0) AS aplicado
  FROM pagos pg
  WHERE pg.tratamiento_id = t.id
    AND NOT COALESCE(pg.es_devolucion,false) AND NOT COALESCE(pg.es_adicional,false)) x
CROSS JOIN LATERAL (
  SELECT COALESCE(sum(pg.monto_recibido),0) AS efectivo
  FROM pagos pg WHERE pg.tratamiento_id = t.id AND COALESCE(pg.es_devolucion,false)) dv
CROSS JOIN LATERAL (
  SELECT COALESCE(sum(al.importe),0) AS a_favor
  FROM asiento_lineas al JOIN asientos a ON a.id = al.asiento_id
  WHERE al.tratamiento_id = t.id AND a.tipo = 'ANULACION' AND al.concepto = 'DEUDA_LIBERA') lb
WHERE x.aplicado - COALESCE(t.total_cobrado,0) > 0.01
  AND abs((x.aplicado - COALESCE(t.total_cobrado,0)) - (dv.efectivo + lb.a_favor)) <= 0.01;

-- Cuanto quitarle a cada pago: del mas reciente hacia atras, hasta cubrir lo que sobra.
CREATE TEMP TABLE _ajuste ON COMMIT DROP AS
WITH acumulado AS (
  SELECT pg.id AS pago_id, d.tratamiento_id, pg.monto_aplicado, d.sobra,
         COALESCE(sum(pg.monto_aplicado) OVER (
           PARTITION BY d.tratamiento_id ORDER BY pg.id DESC
           ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS yaCubierto
  FROM _desfase d
  JOIN pagos pg ON pg.tratamiento_id = d.tratamiento_id
   AND NOT COALESCE(pg.es_devolucion,false) AND NOT COALESCE(pg.es_adicional,false)
   AND COALESCE(pg.monto_aplicado,0) > 0)
SELECT pago_id, tratamiento_id,
       monto_aplicado AS antes,
       LEAST(monto_aplicado, GREATEST(sobra - yaCubierto, 0)) AS quita
FROM acumulado
WHERE LEAST(monto_aplicado, GREATEST(sobra - yaCubierto, 0)) > 0;

\echo ''
\echo '== Paquetes que se ponen al dia =='
SELECT d.tratamiento_id, t.nombre,
       d.total_cobrado AS "total cobrado (no cambia)",
       d.suma_pagos    AS "lo que reclamaban los pagos",
       d.sobra         AS "reclamo de menos"
FROM _desfase d JOIN tratamientos t ON t.id = d.tratamiento_id
ORDER BY d.sobra DESC;

\echo ''
\echo '== Paquetes descuadrados que NO se tocan (revisar a mano) =='
SELECT t.id, t.nombre, COALESCE(t.total_cobrado,0) AS total_cobrado, x.aplicado AS suma_pagos,
       CASE WHEN x.aplicado < COALESCE(t.total_cobrado,0)
            THEN 'el total esta por encima de sus pagos: no es este fallo'
            ELSE 'la diferencia no cuadra con lo devuelto ni con lo liberado' END AS por_que
FROM tratamientos t
CROSS JOIN LATERAL (
  SELECT COALESCE(sum(pg.monto_aplicado),0) AS aplicado FROM pagos pg
  WHERE pg.tratamiento_id = t.id
    AND NOT COALESCE(pg.es_devolucion,false) AND NOT COALESCE(pg.es_adicional,false)) x
WHERE abs(x.aplicado - COALESCE(t.total_cobrado,0)) > 0.01
  AND t.id NOT IN (SELECT tratamiento_id FROM _desfase)
ORDER BY t.id;

-- pagos no tiene updated_at: la fila del cobro no se re-fecha, solo deja de reclamar.
UPDATE pagos p
   SET monto_aplicado = p.monto_aplicado - a.quita
  FROM _ajuste a
 WHERE p.id = a.pago_id;

\echo ''
\echo '== Comprobacion: ningun paquete tocado puede quedar descuadrado =='
SELECT count(*) AS "paquetes tocados",
       count(*) FILTER (WHERE abs(x.aplicado - COALESCE(t.total_cobrado,0)) <= 0.01) AS "cuadrados",
       count(*) FILTER (WHERE abs(x.aplicado - COALESCE(t.total_cobrado,0)) > 0.01)  AS "siguen mal"
FROM _desfase d
JOIN tratamientos t ON t.id = d.tratamiento_id
CROSS JOIN LATERAL (
  SELECT COALESCE(sum(pg.monto_aplicado),0) AS aplicado FROM pagos pg
  WHERE pg.tratamiento_id = t.id
    AND NOT COALESCE(pg.es_devolucion,false) AND NOT COALESCE(pg.es_adicional,false)) x;

-- El seguro: si algun pago hubiera quedado en negativo, nada de esto se aplica.
DO $$
DECLARE n int;
BEGIN
  SELECT count(*) INTO n FROM pagos WHERE monto_aplicado < 0;
  IF n > 0 THEN
    RAISE EXCEPTION 'Quedaron % pagos con monto_aplicado negativo. No se aplica nada.', n;
  END IF;
END $$;

COMMIT;
