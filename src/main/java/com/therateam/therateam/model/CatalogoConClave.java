package com.therateam.therateam.model;

/**
 * Catálogo cuyas filas tienen `key`, la clave estable con la que el código se refiere a una de
 * ellas por nombre ("ANULADA", "PRESENCIAL", "DEVOLUCION"…).
 *
 * Importa al dar de baja: una fila cuya clave está escrita en el código no es configuración del
 * negocio, es parte de la maquinaria, y apagarla dejaría al sistema buscando un estado que ya no
 * puede elegir. Hasta ahora eso lo impedía la llave foránea por accidente. Ahora lo impide
 * {@link com.therateam.therateam.service.BajaLogica}, a propósito y diciendo por qué.
 */
public interface CatalogoConClave extends Catalogo {

    String getKey();
}
