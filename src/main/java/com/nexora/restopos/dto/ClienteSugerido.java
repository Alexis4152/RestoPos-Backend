package com.nexora.restopos.dto;

/**
 * Cliente sugerido al capturar un pedido: sus datos más recientes (nombre, teléfono y la última
 * dirección) para autocompletar.
 *
 * @param id        ficha del cliente en el directorio de la tienda, o null si solo tiene cuenta web
 * @param clienteId cuenta en la página web, o null si no tiene
 * @param pedidos   cuántos pedidos ha hecho en caja
 */
public record ClienteSugerido(Long id, Long clienteId, String nombre, String telefono, String calle, String colonia,
                              String codigoPostal, String direccion, int pedidos) {}
