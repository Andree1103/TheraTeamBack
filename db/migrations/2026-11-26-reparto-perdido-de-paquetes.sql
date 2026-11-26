-- El dinero de un paquete que se quedó sin posarse en ninguna cita vuelve a sus sesiones.
--
-- QUE PASABA: un paquete lleva su propio total_cobrado, y aparte cada cita lleva su monto_pagado.
-- El reparto se hace UNA VEZ, cuando entra la plata. Si después se le agrega una sesión al
-- paquete —se anula una cita y se crea otra en su lugar, se reprograma creando una nueva— esa
-- sesión nace en cero y nadie vuelve a repartir. El dinero de la sesión que reemplazó se queda
-- contado en total_cobrado pero ya no está en ninguna cita.
--
-- Y esa cita quedaba IMPOSIBLE de cobrar. PagoService cobra el menor entre lo que debe el paquete
-- (total - cobrado, que ya era cero) y lo que debe la cita. El menor es cero: no se aplicaba nada
-- y el dinero del paciente se iba entero a saldo a favor, en silencio. El mostrador veía la cita
-- en PARCIAL, cobraba, la cita seguía en PARCIAL, y volvía a intentarlo. A LIAM MAURICIO
-- VILLAVICENCIO DELGADO se le cobraron S/ 37 que ya había pagado, en cinco intentos el mismo día.
--
-- De aquí en adelante lo evita el backend: PagoService#reconciliarRepartoDelPaquete corre al
-- crear una cita dentro de un paquete y al reprogramarla, y además antes de cada cobro. Esta
-- migración es solo para los paquetes que ya quedaron descuadrados.
--
-- LO QUE HACE: a cada paquete donde lo cobrado supera lo que suman sus citas, le reparte la
-- diferencia entre las citas que están cortas, en orden de sesión, topando cada una en su precio.
-- No inventa dinero ni lo mueve entre pacientes: pone donde corresponde lo que el paquete ya
-- tenía registrado como cobrado. total_cobrado NO se toca — es el que está bien.
--
-- Al 26/11/2026 en producción son 6 paquetes y S/ 404.00:
--   109 LUCAS LA HOZ HUAYTALLA          S/ 110.00   (2 sesiones en cero)
--    80 PEDRO RAMIREZ LINGAN            S/  94.00   (2 sesiones en cero)
--     1 LUISA CARMEN APOLINARIO B.      S/  72.00   (2 sesiones en cero)
--    91 Kaori Angeles Ayquipa Ferro     S/  55.00   (1 sesión en cero)
--   106 LIAM MAURICIO VILLAVICENCIO     S/  37.00   (1 sesión con 20 de 57)
--    64 LUISA CARMEN APOLINARIO B.      S/  36.00   (1 sesión en cero)
--
-- NO toca los paquetes donde las citas suman MAS que lo cobrado: quitarle dinero a una cita
-- pagada por una diferencia de origen desconocido sería peor que dejarla como está.
--
-- Idempotente: reaplicarla no cambia ninguna fila.

BEGIN;

WITH
-- Lo que cada paquete tiene cobrado y lo que de verdad está posado en sus citas.
desc_paq AS (
    SELECT t.id AS tratamiento_id,
           t.total_cobrado - COALESCE(SUM(c.monto_pagado), 0) AS sin_repartir
      FROM tratamientos t
      JOIN sesiones s ON s.tratamiento_id = t.id
      LEFT JOIN citas c ON c.id = s.cita_activa_id
     WHERE t.precio_por_sesion > 0
     GROUP BY t.id, t.total_cobrado
    HAVING t.total_cobrado - COALESCE(SUM(c.monto_pagado), 0) > 0.009
),
-- Las citas cortas de esos paquetes, en el orden en que se les repartiría.
cortas AS (
    SELECT c.id AS cita_id,
           d.tratamiento_id,
           d.sin_repartir,
           COALESCE(NULLIF(c.precio, 0), t.precio_por_sesion) - COALESCE(c.monto_pagado, 0) AS le_falta,
           SUM(COALESCE(NULLIF(c.precio, 0), t.precio_por_sesion) - COALESCE(c.monto_pagado, 0))
               OVER (PARTITION BY d.tratamiento_id ORDER BY s.numero, s.id
                     ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS ya_repartido
      FROM desc_paq d
      JOIN tratamientos t ON t.id = d.tratamiento_id
      JOIN sesiones s ON s.tratamiento_id = d.tratamiento_id
      JOIN citas c ON c.id = s.cita_activa_id
     WHERE COALESCE(NULLIF(c.precio, 0), t.precio_por_sesion) - COALESCE(c.monto_pagado, 0) > 0.009
),
-- A cada una le toca lo que le falta, o lo que quede del dinero sin repartir. Lo que no alcance
-- se queda fuera: la cita sigue corta y sigue siendo cobrable, que es lo correcto.
reparto AS (
    SELECT cita_id,
           LEAST(le_falta, GREATEST(sin_repartir - COALESCE(ya_repartido, 0), 0)) AS a_sumar
      FROM cortas
)
UPDATE citas c
   SET monto_pagado = COALESCE(c.monto_pagado, 0) + r.a_sumar,
       estado_pago_id = CASE
           -- A credito se queda como esta: la marca dice quien responde por la deuda y no
           -- depende de cuanto se lleve pagado (ver PagoService#estadoPagoPorMonto).
           WHEN c.estado_pago_id = 7 THEN c.estado_pago_id
           WHEN COALESCE(c.monto_pagado, 0) + r.a_sumar
                >= COALESCE(NULLIF(c.precio, 0), (SELECT t2.precio_por_sesion FROM tratamientos t2
                                                    JOIN sesiones s2 ON s2.tratamiento_id = t2.id
                                                   WHERE s2.cita_activa_id = c.id LIMIT 1)) THEN 3  -- PAGADA
           ELSE 2  -- PARCIAL
       END,
       updated_at = now()
  FROM reparto r
 WHERE c.id = r.cita_id
   AND r.a_sumar > 0.009;

COMMIT;

-- Comprobacion: debe devolver cero filas.
-- SELECT t.id, t.total_cobrado, COALESCE(SUM(c.monto_pagado),0) AS en_citas
--   FROM tratamientos t
--   JOIN sesiones s ON s.tratamiento_id = t.id
--   LEFT JOIN citas c ON c.id = s.cita_activa_id
--  WHERE t.precio_por_sesion > 0
--  GROUP BY t.id, t.total_cobrado
-- HAVING t.total_cobrado - COALESCE(SUM(c.monto_pagado),0) > 0.009;
