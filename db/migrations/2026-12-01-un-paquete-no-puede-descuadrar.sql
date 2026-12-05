-- La regla del dinero de los paquetes, puesta en la base: lo que un paquete dice que tiene
-- cobrado es lo que sus pagos declaran aplicado. Si no, la operacion no se confirma.
--
-- POR QUE HACE FALTA SI EL CODIGO YA ESTA ARREGLADO
--
-- El fallo no fue un descuido: fueron CUATRO copias del mismo olvido, cada una escrita por su
-- lado, en cuatro sitios que devolvian dinero. Hoy los seis caminos pasan por una sola puerta
-- (PagoService.retirarDeLoAplicado) y hay pruebas que lo vigilan, pero eso solo aguanta
-- mientras el proximo que toque dinero use la puerta y alguien ejecute las pruebas.
--
-- Esto no se puede ignorar. Un quinto camino que se olvide del paso no deja datos torcidos:
-- falla en el acto, con el nombre del paquete y las dos cifras.
--
-- Misma tecnica que tg_asiento_cuadra, que ya vigila el libro desde 2026-10-08.
--
-- POR QUE VA AHORA Y NO ANTES
--
-- Puesto antes de limpiar, cualquier operacion que tocara uno de los 28 paquetes descuadrados
-- habria fallado: cobrar, anular o editar a esos pacientes habria dado error. Primero la
-- migracion 2026-11-27, que los puso al dia; este es el cierre.
--
-- POR QUE DIFERIDO
--
-- A mitad de una transaccion el paquete esta medio escrito y descuadra por fuerza: se baja el
-- total y luego los pagos, o al reves. Lo que no puede es quedar asi AL CONFIRMAR. De ahi
-- DEFERRABLE INITIALLY DEFERRED: comprueba al cierre, no a cada linea.
--
-- QUE SE VIGILA Y QUE NO
--
-- Solo PAQUETES. La misma suma que usa CuadreService, sin excluir nada: las devoluciones no
-- estorban porque nacen con monto_aplicado en 0, y las ventas de producto (es_adicional) nunca
-- cuelgan de un paquete. Si las dos expresiones no fueran identicas, el reconciliador y el
-- trigger podrian contradecirse.
--
-- Las CITAS sueltas quedan FUERA a proposito, aunque el reconciliador tambien las compare:
--   - CuadreService excluye las anuladas, las inasistencias y las reprogramadas, porque ahi
--     monto_pagado se puso a cero a proposito mientras el pago sigue existiendo como historia.
--     O sea: el invariante de citas todavia no se cumple siempre, y un trigger no entiende de
--     excepciones por estado.
--   - Y hay al menos una cita mal en produccion hoy (la 76, con dos cobros de S/ 60 apuntandole
--     desde la carga inicial). Un trigger sobre citas haria fallar cualquier operacion que la
--     tocara.
-- Cuando esa cita este resuelta y se pueda quitar la exclusion por estado del reconciliador,
-- este mismo trigger se extiende a citas. Hoy seria cerrar una puerta sobre un pie.
--
-- SE NIEGA A INSTALARSE SI LOS DATOS NO ESTAN LIMPIOS
--
-- Es lo primero que hace. Instalarlo sobre datos torcidos no los arregla: deja un sistema donde
-- esos pacientes no se pueden tocar, y el error aparece dias despues en la cara de quien cobra.
-- Si encuentra alguno, aborta y los nombra.
--
-- Idempotente: se puede reaplicar sin romper nada.

BEGIN;

-- ── El seguro: nada de esto se instala sobre datos que ya no cuadran ────────────────────────
DO $$
DECLARE
  n int;
  detalle text;
BEGIN
  SELECT count(*), string_agg(format('  #%s %s: dice %s, sus pagos suman %s',
                                     z.id, COALESCE(z.nombre,'(sin nombre)'), z.guardado, z.calculado),
                               E'\n' ORDER BY z.id)
    INTO n, detalle
    FROM (SELECT t.id, t.nombre, COALESCE(t.total_cobrado,0) AS guardado, x.calculado
            FROM tratamientos t
            CROSS JOIN LATERAL (SELECT COALESCE(sum(pg.monto_aplicado),0) AS calculado
                                  FROM pagos pg WHERE pg.tratamiento_id = t.id) x
           WHERE abs(COALESCE(t.total_cobrado,0) - x.calculado) > 0.01) z;

  IF n > 0 THEN
    RAISE EXCEPTION E'Hay % paquete(s) que ya no cuadran. El candado NO se instala.\n%\nAplica antes db/migrations/2026-11-27-pagos-que-reclaman-dinero-ya-devuelto.sql, y revisa a mano los que esa migracion se niegue a tocar.', n, detalle;
  END IF;

  RAISE NOTICE 'Los paquetes cuadran. Instalando el candado.';
END $$;

-- ── La regla ───────────────────────────────────────────────────────────────────────────────
CREATE OR REPLACE FUNCTION paquete_cuadra() RETURNS TRIGGER AS $$
DECLARE
  ids        BIGINT[] := '{}';
  v_trat     BIGINT;
  v_nombre   TEXT;
  v_guardado NUMERIC(12,2);
  v_pagos    NUMERIC(12,2);
BEGIN
  -- Que paquete(s) hay que revisar. Un pago que cambia de paquete deja dos tocados, no uno:
  -- el que lo pierde y el que lo gana.
  IF TG_TABLE_NAME = 'tratamientos' THEN
    ids := ARRAY[NEW.id];
  ELSE
    IF TG_OP <> 'INSERT' THEN ids := ids || OLD.tratamiento_id; END IF;
    IF TG_OP <> 'DELETE' THEN ids := ids || NEW.tratamiento_id; END IF;
  END IF;

  FOREACH v_trat IN ARRAY ids LOOP
    -- Un pago suelto, sin paquete detras, no tiene nada que cuadrar aqui.
    CONTINUE WHEN v_trat IS NULL;

    SELECT COALESCE(t.total_cobrado,0), t.nombre
      INTO v_guardado, v_nombre
      FROM tratamientos t WHERE t.id = v_trat;

    -- El paquete se borro en esta misma transaccion: no queda nada que comprobar.
    CONTINUE WHEN NOT FOUND;

    SELECT COALESCE(sum(pg.monto_aplicado),0)
      INTO v_pagos
      FROM pagos pg WHERE pg.tratamiento_id = v_trat;

    -- El mismo margen que usa CuadreService, para que no puedan contradecirse.
    IF abs(v_guardado - v_pagos) > 0.01 THEN
      RAISE EXCEPTION 'El paquete % (%) dice tener cobrado S/ % pero sus pagos declaran S/ % (diferencia S/ %). Quien retira dinero de una deuda ya cubierta tiene que bajar el monto_aplicado del cobro que lo puso: usa PagoService.retirarDeLoAplicado.',
        v_trat, COALESCE(v_nombre,'sin nombre'), v_guardado, v_pagos, (v_guardado - v_pagos);
    END IF;
  END LOOP;

  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

-- ── Los dos lados por los que se puede romper ──────────────────────────────────────────────
--
-- Por los pagos (cobrar, retirar, borrar, mover de paquete) y por el paquete (cambiar su total
-- cobrado). Vigilar solo uno dejaria la puerta abierta por el otro.

DROP TRIGGER IF EXISTS tg_paquete_cuadra_pagos ON pagos;
CREATE CONSTRAINT TRIGGER tg_paquete_cuadra_pagos
  AFTER INSERT OR UPDATE OR DELETE ON pagos
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW EXECUTE FUNCTION paquete_cuadra();

DROP TRIGGER IF EXISTS tg_paquete_cuadra_tratamiento ON tratamientos;
CREATE CONSTRAINT TRIGGER tg_paquete_cuadra_tratamiento
  AFTER INSERT OR UPDATE ON tratamientos
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW EXECUTE FUNCTION paquete_cuadra();

COMMIT;

SELECT c.relname AS tabla, t.tgname AS candado, t.tginitdeferred AS diferido
  FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
 WHERE t.tgname LIKE 'tg_paquete_cuadra%'
 ORDER BY 1;
