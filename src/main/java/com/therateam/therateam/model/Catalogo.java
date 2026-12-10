package com.therateam.therateam.model;

/**
 * Una fila de los catálogos que se administran desde Configuraciones: áreas, especialidades,
 * tipos de terapia, métodos de pago, estados, sedes, plantillas de paquete…
 *
 * Existe por una razón concreta: las dieciséis tablas tenían la columna `activo` y ninguna la
 * usaba al eliminar. El borrado era físico, y como todas ellas están apuntadas por una llave
 * foránea que bloquea, el DELETE reventaba en cuanto la fila se había usado una sola vez; en
 * pantalla se leía "Error al eliminar" y nada más. El único caso en que funcionaba era el de la
 * fila que nunca se usó, y ahí se la llevaba de verdad, sin vuelta atrás.
 *
 * Con esta interfaz la regla vive en {@link com.therateam.therateam.service.BajaLogica} y no en
 * dieciséis copias del mismo método de tres líneas.
 */
public interface Catalogo {

    Long getId();

    String getNombre();

    Boolean getActivo();

    void setActivo(Boolean activo);
}
