package com.nexora.restopos.dto;

import java.time.LocalDateTime;

/**
 * Cliente sugerido al capturar un pedido (autocompletar nombre, teléfono y la última dirección).
 * Sale de los pedidos anteriores de la tienda y de los clientes registrados en la página web.
 *
 * @param clienteId    cliente registrado en la página web, o null si solo hay pedidos
 * @param pedidos      cuántos pedidos tiene en la tienda (últimos 12 meses)
 * @param ultimoPedido fecha del pedido más reciente, o null si solo está registrado
 */
public record ClienteSugerido(Long clienteId, String nombre, String telefono, String calle, String colonia,
                              String codigoPostal, String direccion, int pedidos, LocalDateTime ultimoPedido) {}
