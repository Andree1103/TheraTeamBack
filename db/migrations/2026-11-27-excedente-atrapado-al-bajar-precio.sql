-- Devuelve al saldo a favor el dinero que quedo atrapado en citas cobradas de mas.
--
-- QUE PASO
--
-- La mayoria de tipos de terapia no tiene precio recomendado cargado, y recepcion no puede fijar
-- el precio al crear una cita: solo un admin. Para que cobrar fuera posible, el sistema toma el
-- importe cobrado como precio de la cita. Bien. El problema venia despues: cuando alguien
-- escribia el precio de verdad y era MENOR que lo ya cobrado, la cita se quedaba con el importe
-- viejo encima y la diferencia no iba a ningun sitio. Ni al saldo del paciente, ni a una
-- devolucion, ni a otra cita. Solo se veia restando precio y pagado a mano.
--
-- El caso que lo destapo: CRISTOPHER ROLANDO CASTILLO ZUÑIGA pago S/ 30 por una terapia de S/ 25
-- el 26/11 y los S/ 5 de vuelto no aparecieron por ningun lado.
--
-- El codigo ya no lo permite (CitaService#devolverExcedenteDePrecio, llamado desde update y
-- corregirAtencion): bajar el precio por debajo de lo cobrado devuelve la diferencia al saldo,
-- se la descuenta al pago que la atribuia a la cita, y la anota en el libro. Esto arregla lo que
-- quedo de antes.
--
-- LAS OCHO CITAS, S/ 89.00 EN TOTAL
--
--   cita 626   17/10  ELENA ELIZABETH HONORIO CERNA      60 cobrado 80  -> 20 a favor  (pago 803)
--   cita 2006  02/11  JAIME AMERICO GUERRERO LOPEZ       40 cobrado 60  -> 20 a favor  (pago 1660)
--   cita 860   20/10  AMAIA KRISTEL PEREZ OLIVARES       40 cobrado 50  -> 10 a favor  (pago 963)
--   cita 2331  05/11  RAYNIEL MATHIAS MORENO PINO        50 cobrado 60  -> 10 a favor  (pago 1806)
--   cita 2039  11/11  BRUCCE LEONEL ROBLES GOÑE          50 cobrado 60  -> 10 a favor  (pago 1977)
--   cita 3161  17/11  JOSEPH HELAMAN GUERRERO RAYME      40 cobrado 50  -> 10 a favor  (pago 2372)
--   cita 3852  26/11  CRISTOPHER ROLANDO CASTILLO ZUÑIGA 25 cobrado 30  ->  5 a favor  (pago 2855)
--   cita 2159  27/11  RENZO STEFANO MAYNICTA HINOSTROZA  46 cobrado 50  ->  4 a favor  (pago 1707)
--
-- Ninguna es de un paquete, asi que no hay ningun total_cobrado que ajustar. El criterio es
-- generico igualmente, por si aparece alguna entre este volcado y el momento de aplicarla.
--
-- QUE SE TOCA DE CADA UNA
--
--   1. pacientes.saldo_a_favor sube el excedente, con su linea en saldo_movimientos.
--   2. El pago que se lo atribuia a la cita baja su monto_aplicado y sube su saldo_generado por
--      el mismo importe. Esto NO es cosmetico: CuadreService compara monto_pagado de la cita
--      contra la suma de monto_aplicado de sus pagos y ofrece corregirlo escribiendo la suma en
--      la cita. Si los pagos se quedaran diciendo 30, el primer "corregir" del reconciliador
--      devolveria la cita a 30 y el paciente se quedaria con los 5 a favor Y los 5 encima.
--      monto_recibido no se toca: lo que entro por caja ese dia fue lo que fue.
--   3. citas.monto_pagado baja al precio y el estado de pago se reescribe.
--   4. El libro recibe un asiento ANULACION por cada una: DEUDA_LIBERA contra CREDITO_GENERA.
--      No se reescribe ninguna linea vieja — asi se corrige todo en este libro. El trigger
--      asiento_cuadra comprueba la ecuacion en el COMMIT, asi que si algo no cuadrara la
--      migracion entera no entra.
--
-- Aparte quedan dos citas de la importacion vieja con precios con centimos —713 (35.97 cobrado
-- 36.00) y 1508 (34.98 cobrado 35.00)—. No son este problema: a nadie le sobraron 3 centimos, lo
-- que paso es que se cobro la cifra redonda de un precio importado con decimales. Se les sube el
-- precio a lo que se cobro, que es lo que realmente valieron, y no se inventa un movimiento de
-- saldo de S/ 0.03.

BEGIN;

-- La lista, con el cobro del que sale cada excedente. Se guarda antes de tocar nada: las pasadas
-- siguientes tienen que ver exactamente las mismas filas, y ya no podrian reconocerlas.
--
-- El cobro es el mas reciente de la cita que no sea devolucion ni venta de producto: el
-- excedente lo dejo el ultimo que se registro. `respaldo` es lo que el paciente habia puesto de
-- verdad detras de ese cobro —el dinero que entro mas el credito suyo que se consumio—; lo que
-- no tenga respaldo no puede volver como credito, seria reconocerle algo que nunca puso.
CREATE TEMP TABLE excedentes ON COMMIT DROP AS
SELECT c.id              AS cita_id,
       c.paciente_id,
       c.terapeuta_id,
       c.precio,
       c.monto_pagado,
       (c.monto_pagado - c.precio)::numeric(12,2) AS exceso,
       COALESCE(tt.nombre, 'la cita') AS tipo_nombre,
       to_char(c.fecha_inicio, 'DD/MM/YYYY HH24:MI') AS cuando,
       s.tratamiento_id,
       pg.id             AS pago_id,
       pg.monto_aplicado AS pago_aplicado,
       LEAST(
         (c.monto_pagado - c.precio),
         COALESCE(pg.monto_recibido, 0)
           + GREATEST(COALESCE(pg.saldo_previo, 0) - COALESCE(pg.saldo_generado, 0), 0)
       )::numeric(12,2) AS respaldo
  FROM citas c
  LEFT JOIN tipos_terapia tt    ON tt.id = c.tipo_terapia_id
  LEFT JOIN sesiones s          ON s.id = c.sesion_id
  JOIN cat_estados_pago_cita ep ON ep.id = c.estado_pago_id
  LEFT JOIN LATERAL (
        SELECT p2.* FROM pagos p2
         WHERE p2.cita_id = c.id
           AND NOT COALESCE(p2.es_devolucion, false)
           AND NOT COALESCE(p2.es_adicional, false)
         ORDER BY p2.id DESC LIMIT 1) pg ON true
 WHERE c.eliminado = false
   AND c.precio IS NOT NULL
   AND c.monto_pagado IS NOT NULL
   AND c.monto_pagado - c.precio >= 0.50    -- por debajo de eso es redondeo de la importacion
   -- Solo los estados de pago que se derivan del dinero. DESCONTADA (inasistencia que se cobro),
   -- DEVUELTO, A_FAVOR y A_CREDITO no se derivan del precio sino de una decision, y ninguna cita
   -- de produccion esta en esa situacion: las ocho estan PAGADA. Si apareciera alguna, se mira a
   -- mano antes de moverle el dinero.
   AND ep.key IN ('PAGADA', 'PARCIAL', 'SIN_PAGO');

-- Si alguna cita no tuviera un cobro del que descontar el excedente, o el cobro no diera para
-- tanto, no se arregla a medias: se para y se mira a mano. En el volcado del 27/11 las ocho
-- tienen su pago y les sobra de donde.
DO $$
DECLARE n INT;
BEGIN
  SELECT count(*) INTO n FROM excedentes
   WHERE pago_id IS NULL OR COALESCE(pago_aplicado, 0) < exceso;
  IF n > 0 THEN
    RAISE EXCEPTION 'Hay % cita(s) con excedente cuyo cobro no lo cubre. Revisalas a mano antes de aplicar esta migracion.', n;
  END IF;
END $$;

-- 1) El excedente con respaldo sube al saldo a favor del paciente.
--    Un paciente puede tener mas de una cita afectada (aqui no pasa, pero el acumulado lo cubre).
UPDATE pacientes p
   SET saldo_a_favor = COALESCE(p.saldo_a_favor, 0) + x.total
  FROM (SELECT paciente_id, SUM(respaldo) AS total FROM excedentes GROUP BY paciente_id) x
 WHERE p.id = x.paciente_id
   AND x.total > 0;

-- 2) Su linea en el historial del saldo, con el saldo ya actualizado como resultante. Mismo
--    texto que escribe el codigo a partir de ahora, para que el historial se lea igual venga de
--    donde venga.
INSERT INTO saldo_movimientos (paciente_id, monto, saldo_resultante, motivo, cita_id, terapeuta_id, fecha)
SELECT x.paciente_id,
       x.respaldo,
       p.saldo_a_favor,
       'Se le bajo el precio a ' || x.tipo_nombre || ' del ' || x.cuando
         || ' — los S/ ' || to_char(x.exceso, 'FM999999990.00') || ' cobrados de mas quedan a favor',
       x.cita_id,
       x.terapeuta_id,
       now()
  FROM excedentes x
  JOIN pacientes p ON p.id = x.paciente_id
 WHERE x.respaldo > 0;

-- 3) El cobro deja de atribuirle ese dinero a la cita y lo declara saldo generado.
--    monto_recibido no se toca: por caja entro lo que entro.
UPDATE pagos pg
   SET monto_aplicado = pg.monto_aplicado - x.exceso,
       saldo_generado = COALESCE(pg.saldo_generado, 0) + x.exceso
  FROM excedentes x
 WHERE pg.id = x.pago_id;

-- 4) Si alguna fuera de un paquete, el paquete deja de decir que tiene cobrado ese dinero:
--    total_cobrado respalda lo que muestran sus citas, y dejarlo arriba haria que la
--    reconciliacion de RepartoPaqueteService volviera a posar el excedente sobre la cita.
UPDATE tratamientos t
   SET total_cobrado = GREATEST(COALESCE(t.total_cobrado, 0) - x.total, 0)
  FROM (SELECT tratamiento_id, SUM(exceso) AS total
          FROM excedentes WHERE tratamiento_id IS NOT NULL
         GROUP BY tratamiento_id) x
 WHERE t.id = x.tratamiento_id;

-- 5) La cita se queda con lo que vale. Todas estaban cobradas por encima de su precio, asi que
--    al bajarlas a precio = pagado siguen PAGADA; se escribe explicito para no depender de eso.
UPDATE citas c
   SET monto_pagado   = x.precio,
       estado_pago_id = (SELECT id FROM cat_estados_pago_cita WHERE key = 'PAGADA')
  FROM excedentes x
 WHERE c.id = x.cita_id;

-- 6) El libro: un asiento por cita que retira la deuda que ese dinero cubria y la reconoce como
--    credito del paciente. Lo que no tenia respaldo se retira como constancia.
WITH nuevos AS (
  INSERT INTO asientos (tipo, fecha, paciente_id, pago_id, nota)
  SELECT 'ANULACION', now(), x.paciente_id, x.pago_id,
         'Se le bajo el precio a ' || x.tipo_nombre || ' del ' || x.cuando
           || ' — los S/ ' || to_char(x.exceso, 'FM999999990.00') || ' cobrados de mas quedan a favor'
    FROM excedentes x
  RETURNING id, pago_id
)
INSERT INTO asiento_lineas (asiento_id, concepto, importe, cita_id, tratamiento_id)
SELECT n.id, l.concepto, l.importe,
       CASE WHEN l.concepto = 'DEUDA_LIBERA' THEN x.cita_id END,
       CASE WHEN l.concepto = 'DEUDA_LIBERA' THEN x.tratamiento_id END
  FROM nuevos n
  JOIN excedentes x ON x.pago_id = n.pago_id
  CROSS JOIN LATERAL (VALUES
      ('DEUDA_LIBERA',      x.exceso),
      ('CREDITO_GENERA',    x.respaldo),
      ('CONSTANCIA_LIBERA', x.exceso - x.respaldo)
  ) AS l(concepto, importe)
 WHERE l.importe > 0;

-- 7) Las dos de la importacion con centimos: el precio pasa a ser lo que se cobro.
--    No mueve dinero, solo deja de haber una diferencia de centimos que nadie puede cobrar.
UPDATE citas c
   SET precio = c.monto_pagado
 WHERE c.eliminado = false
   AND c.precio IS NOT NULL
   AND c.monto_pagado IS NOT NULL
   AND c.monto_pagado - c.precio > 0
   AND c.monto_pagado - c.precio < 0.50;

COMMIT;
