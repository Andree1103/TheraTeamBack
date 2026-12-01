-- Permiso por rol para ver la pestana "Mes" de Caja: lo cobrado en el mes entero.
--
-- El resto de la pantalla de Caja es el arqueo de UN turno: lo que entro, lo que salio y lo que
-- tiene que haber en el cajon al firmar. El total del mes no sirve para cuadrar nada; sirve para
-- saber como va el negocio. Son dos preguntas distintas y no tienen por que verlas los mismos.
--
-- Va aparte de puede_ver_saldo_inicial aunque las dos sean cifras de direccion. El saldo inicial
-- es cuanto hay acumulado; esto es cuanto se facturo en el mes. Se puede querer dar lo segundo
-- sin lo primero —a quien lleva las metas del mes, por ejemplo— y con una sola bandera eso no se
-- podria.
--
-- Mismo patron que "exportar a Excel", "ver celular de pacientes", "corregir atencion" y "ver
-- saldo inicial": una bandera en el rol, no un hasRole('ADMIN') clavado en el codigo. Se decide
-- desde Seguridad > Roles sin tocar nada de esto.
--
-- QUIEN ARRANCA CON EL
--
-- ADM y GER, los dos roles de direccion, por el mismo criterio que se uso para el saldo inicial:
-- GERENTE es el rol del dueno y dejarlo fuera habria parecido una averia al desplegar. Los
-- operativos —Cajero, Encargado, Terapeuta, Paciente— arrancan sin el, que es de lo que se trata.
-- OPERACIONES tambien queda fuera: por el nombre es gestion diaria, no direccion. Si resulta que
-- debe verlo, se activa desde la pantalla.
--
-- El endpoint comprueba el permiso por su cuenta (@PreAuthorize en CajaController): esconder la
-- pestana no protege una URL que cualquiera puede llamar con el token que ya tiene.
--
-- Idempotente: se puede reaplicar sin romper nada.

BEGIN;

ALTER TABLE cat_roles
    ADD COLUMN IF NOT EXISTS puede_ver_ingresos_mes BOOLEAN NOT NULL DEFAULT false;

UPDATE cat_roles
   SET puede_ver_ingresos_mes = true
 WHERE UPPER(key) IN ('ADM', 'ADMIN', 'GER')
    OR UPPER(nombre) LIKE 'ADMINISTRADOR%'
    OR UPPER(nombre) LIKE 'GERENTE%';

COMMIT;

SELECT key, nombre, puede_ver_saldo_inicial, puede_ver_ingresos_mes FROM cat_roles ORDER BY id;
