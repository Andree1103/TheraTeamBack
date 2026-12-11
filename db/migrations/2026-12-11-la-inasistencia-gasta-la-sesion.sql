-- Una inasistencia gasta la sesion del paquete, y la cuenta la lleva la base.
--
-- EL FALLO
--
-- Un paquete de 6 sesiones de GONZALO AUQUI AGUILAR decia "3/6" cuando al paciente le quedaba
-- UNA: habia 3 atendidas, 2 inasistencias cobradas y 1 por dar. Las inasistencias no se
-- descontaban de ninguna parte.
--
-- No era un descuido del codigo: estaba escrito asi a proposito en
-- db/migrations/2026-09-21-atencion-inasistencia.sql ("una inasistencia no cuenta como sesion
-- atendida") y repetido en el comentario de AtencionClinicaService.registrarInasistencia. La
-- clinica lo corrigio el 11/12/2026: la hora se reservo y el terapeuta estuvo ahi, asi que la
-- sesion se gasta — se le haya cobrado la penalidad o no.
--
-- EN PRODUCCION, HOY: 20 paquetes de 153 cambian. Diez de ellos pasan a estar llenos (por
-- ejemplo PAOLO ANDRE CACERES MAYTA 8/10 -> 10/10 y SAMANTHA ROUS PAREDES QUISPE 4/8 -> 8/8):
-- son pacientes a los que la pantalla les sigue prometiendo sesiones que ya no tienen.
--
-- LA EXCEPCION: LA INASISTENCIA CON DEVOLUCION
--
-- Si al no venir se le devuelve el dinero, esa sesion NO se gasta: SALE del paquete.
-- CitaService.elPaqueteDejaDeCobrarEsaSesion ya le baja el total_sesiones, porque monto_total
-- se calcula multiplicando y si no el paciente apareceria debiendo lo que acaba de recuperar.
-- Contarla ademas como gastada seria descontarla dos veces. No es teorico: sin esta exclusion,
-- 15 paquetes de produccion quedarian con mas sesiones usadas que sesiones — el de MILAGROS
-- QUISPE SALVATIERRA en 10 de 9.
--
-- POR QUE LA CUENTA SE MUDA A LA BASE
--
-- La llevaba Java sumando y restando de uno en uno en TRES sitios (registrar la atencion,
-- borrarla, y sacar la cita de ASISTIDA desde la edicion). Cualquier camino que se olvidara del
-- paso descuadraba el contador en silencio: en produccion ya habia uno asi (el paquete 131,
-- decia 3 con 4 atendidas). Y lo de fondo: los tres sitios miraban solo ASISTIDA, asi que no
-- habia donde poner la regla nueva sin escribirla una cuarta vez.
--
-- Ahora la columna la mantiene este trigger y en Java es de solo lectura, igual que monto_total
-- y sesiones_pendientes, que ya se calculaban aqui. El codigo nuevo que cambie una cita acierta
-- sin tener que acordarse de nada.
--
-- POR QUE LA COLUMNA SIGUE LLAMANDOSE sesiones_atendidas
--
-- deploy.sh aplica las migraciones con el backend VIEJO todavia en pie: solo admite cambios
-- aditivos. Renombrarla dejaria la aplicacion caida entre el paso 3 y el paso 4. El nombre
-- honesto (sesionesUsadas) esta en el codigo y aqui queda un COMMENT que lo avisa.
--
-- Idempotente: se puede reaplicar sin romper nada.

BEGIN;

COMMENT ON COLUMN tratamientos.sesiones_atendidas IS
  'Sesiones GASTADAS del paquete: atendidas + inasistencias (sin contar las inasistencias a las '
  'que se devolvio el dinero, que salen del paquete bajando total_sesiones). El nombre dice '
  '"atendidas" por historia: hasta 2026-12-11 solo contaba esas. Renombrarla exige parar el '
  'servicio, porque deploy.sh migra con el backend viejo corriendo. NO SE ESCRIBE A MANO: la '
  'mantiene el trigger tg_sesiones_usadas y en Java es de solo lectura.';

-- ── La cuenta, en un solo sitio ─────────────────────────────────────────────────────────────
--
-- Tiene que decir exactamente lo mismo que SesionRepository.contarSesionesUsadas. Si las dos
-- se separaran, la pantalla y la base dirian cosas distintas del mismo paquete.
CREATE OR REPLACE FUNCTION sesiones_usadas_de(p_tratamiento BIGINT) RETURNS integer AS $$
  SELECT count(*)::int
    FROM sesiones s
    JOIN citas c            ON c.id = s.cita_activa_id
    JOIN cat_estados_cita e ON e.id = c.estado_id
    LEFT JOIN atencion_clinica a ON a.cita_id = c.id
   WHERE s.tratamiento_id = p_tratamiento
     AND c.eliminado = false
     -- Las tres claves de inasistencia mas ASISTIDA. Las dos de nombre largo estan desactivadas
     -- en el catalogo pero siguen ahi; es la misma lista que EstadosDeCita.GASTAN_LA_SESION.
     AND e.key IN ('ASISTIDA', 'NO_ASISTIO', 'INASISTENCIA', 'INASISTENCIA SIN')
     -- La inasistencia devuelta no se gasto: se fue del paquete.
     AND NOT (COALESCE(a.con_devolucion, false) AND COALESCE(a.monto_devuelto, 0) > 0);
$$ LANGUAGE sql STABLE;

CREATE OR REPLACE FUNCTION tg_sesiones_usadas() RETURNS TRIGGER AS $$
DECLARE
  citas_tocadas BIGINT[] := '{}';
  ids           BIGINT[] := '{}';
  v_trat        BIGINT;
  v_nuevo       int;
BEGIN
  -- Que paquete(s) hay que recontar. Una sesion que cambia de paquete deja dos tocados.
  IF TG_TABLE_NAME = 'sesiones' THEN
    IF TG_OP <> 'INSERT' THEN ids := ids || OLD.tratamiento_id; END IF;
    IF TG_OP <> 'DELETE' THEN ids := ids || NEW.tratamiento_id; END IF;
  ELSE
    IF TG_TABLE_NAME = 'citas' THEN
      IF TG_OP <> 'INSERT' THEN citas_tocadas := citas_tocadas || OLD.id; END IF;
      IF TG_OP <> 'DELETE' THEN citas_tocadas := citas_tocadas || NEW.id; END IF;
    ELSE  -- atencion_clinica: cambia con_devolucion / monto_devuelto
      IF TG_OP <> 'INSERT' THEN citas_tocadas := citas_tocadas || OLD.cita_id; END IF;
      IF TG_OP <> 'DELETE' THEN citas_tocadas := citas_tocadas || NEW.cita_id; END IF;
    END IF;
    -- Solo cuenta la cita ACTIVA de la sesion: una cita reprogramada deja dos citas sobre la
    -- misma sesion y la vieja ya no apunta a nadie.
    SELECT COALESCE(array_agg(DISTINCT s.tratamiento_id), '{}')
      INTO ids
      FROM sesiones s
     WHERE s.cita_activa_id = ANY(citas_tocadas);
  END IF;

  FOREACH v_trat IN ARRAY ids LOOP
    CONTINUE WHEN v_trat IS NULL;
    v_nuevo := sesiones_usadas_de(v_trat);
    -- Solo se escribe si cambia: asi una cita que se guarda sin mover nada no genera un UPDATE
    -- de tratamientos por cada vez.
    UPDATE tratamientos SET sesiones_atendidas = v_nuevo
     WHERE id = v_trat AND sesiones_atendidas IS DISTINCT FROM v_nuevo;
  END LOOP;

  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

-- ── Los tres sitios por los que puede cambiar ───────────────────────────────────────────────
--
-- La cita (su estado o su borrado logico), la sesion (a que paquete pertenece y que cita tiene
-- activa) y la atencion (si se devolvio el dinero). Vigilar solo uno dejaria la puerta abierta
-- por los otros dos. Con WHEN para no recontar en cada guardado que no toca nada de esto.

DROP TRIGGER IF EXISTS tg_sesiones_usadas_cita ON citas;
CREATE TRIGGER tg_sesiones_usadas_cita
  AFTER INSERT OR DELETE ON citas
  FOR EACH ROW EXECUTE FUNCTION tg_sesiones_usadas();

DROP TRIGGER IF EXISTS tg_sesiones_usadas_cita_upd ON citas;
CREATE TRIGGER tg_sesiones_usadas_cita_upd
  AFTER UPDATE ON citas
  FOR EACH ROW
  WHEN (OLD.estado_id IS DISTINCT FROM NEW.estado_id
     OR OLD.eliminado IS DISTINCT FROM NEW.eliminado)
  EXECUTE FUNCTION tg_sesiones_usadas();

DROP TRIGGER IF EXISTS tg_sesiones_usadas_sesion ON sesiones;
CREATE TRIGGER tg_sesiones_usadas_sesion
  AFTER INSERT OR DELETE ON sesiones
  FOR EACH ROW EXECUTE FUNCTION tg_sesiones_usadas();

DROP TRIGGER IF EXISTS tg_sesiones_usadas_sesion_upd ON sesiones;
CREATE TRIGGER tg_sesiones_usadas_sesion_upd
  AFTER UPDATE ON sesiones
  FOR EACH ROW
  WHEN (OLD.tratamiento_id IS DISTINCT FROM NEW.tratamiento_id
     OR OLD.cita_activa_id IS DISTINCT FROM NEW.cita_activa_id)
  EXECUTE FUNCTION tg_sesiones_usadas();

DROP TRIGGER IF EXISTS tg_sesiones_usadas_atencion ON atencion_clinica;
CREATE TRIGGER tg_sesiones_usadas_atencion
  AFTER INSERT OR DELETE ON atencion_clinica
  FOR EACH ROW EXECUTE FUNCTION tg_sesiones_usadas();

DROP TRIGGER IF EXISTS tg_sesiones_usadas_atencion_upd ON atencion_clinica;
CREATE TRIGGER tg_sesiones_usadas_atencion_upd
  AFTER UPDATE ON atencion_clinica
  FOR EACH ROW
  WHEN (OLD.cita_id IS DISTINCT FROM NEW.cita_id
     OR OLD.con_devolucion IS DISTINCT FROM NEW.con_devolucion
     OR OLD.monto_devuelto IS DISTINCT FROM NEW.monto_devuelto)
  EXECUTE FUNCTION tg_sesiones_usadas();

-- ── Poner al dia lo que ya existe ───────────────────────────────────────────────────────────

DO $$
DECLARE
  n int;
  detalle text;
BEGIN
  SELECT count(*), string_agg(format('  #%s %s: %s -> %s de %s',
                                     z.id, COALESCE(z.nombre,'(sin nombre)'),
                                     z.antes, z.ahora, z.total),
                              E'\n' ORDER BY z.id)
    INTO n, detalle
    FROM (SELECT t.id, t.nombre, t.sesiones_atendidas AS antes,
                 sesiones_usadas_de(t.id) AS ahora, t.total_sesiones AS total
            FROM tratamientos t) z
   WHERE z.antes IS DISTINCT FROM z.ahora;

  IF n > 0 THEN
    RAISE NOTICE E'Se ponen al dia % paquete(s):\n%', n, detalle;
  ELSE
    RAISE NOTICE 'Ningun paquete cambia: ya estaban todos al dia.';
  END IF;
END $$;

UPDATE tratamientos t
   SET sesiones_atendidas = sesiones_usadas_de(t.id)
 WHERE t.sesiones_atendidas IS DISTINCT FROM sesiones_usadas_de(t.id);

-- Un paquete con mas sesiones gastadas que sesiones no deberia existir: significaria que se le
-- bajo el total por debajo de lo que ya se habia dado. "Sesiones pendientes" saldria en
-- negativo. En produccion a 11/12/2026 no hay ninguno; si aparece, se avisa y se mira a mano —
-- parar el despliegue por esto seria peor que dejarlo pasar.
DO $$
DECLARE n int; detalle text;
BEGIN
  SELECT count(*), string_agg(format('  #%s %s: %s usadas de %s',
                                     t.id, COALESCE(t.nombre,'(sin nombre)'),
                                     t.sesiones_atendidas, t.total_sesiones), E'\n' ORDER BY t.id)
    INTO n, detalle
    FROM tratamientos t WHERE t.sesiones_atendidas > t.total_sesiones;
  IF n > 0 THEN
    RAISE WARNING E'OJO: % paquete(s) con mas sesiones usadas que sesiones:\n%', n, detalle;
  END IF;
END $$;

-- ── Y la sesion deja de decir que espera hueco ──────────────────────────────────────────────
--
-- Una sesion perdida por inasistencia se quedaba en "Pendiente de agendar", que es lo que se lee
-- en la ficha del paquete: suena a que todavia se le va a dar. La clave NO_ASISTIO existe en
-- cat_estados_sesion desde el principio y no la usaba nadie.
UPDATE sesiones s
   SET estado_id = (SELECT id FROM cat_estados_sesion WHERE key = 'NO_ASISTIO')
  FROM citas c, cat_estados_cita e
 WHERE c.id = s.cita_activa_id
   AND e.id = c.estado_id
   AND c.eliminado = false
   AND e.key IN ('NO_ASISTIO', 'INASISTENCIA', 'INASISTENCIA SIN')
   AND s.estado_id IS DISTINCT FROM (SELECT id FROM cat_estados_sesion WHERE key = 'NO_ASISTIO');

COMMIT;

-- ── Que quedo ───────────────────────────────────────────────────────────────────────────────
SELECT c.relname AS tabla, t.tgname AS trigger
  FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
 WHERE t.tgname LIKE 'tg_sesiones_usadas%'
 ORDER BY 1, 2;

SELECT count(*) FILTER (WHERE sesiones_atendidas = sesiones_usadas_de(id)) AS al_dia,
       count(*) FILTER (WHERE sesiones_atendidas <> sesiones_usadas_de(id)) AS descuadrados,
       count(*) AS paquetes
  FROM tratamientos;
