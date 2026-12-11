package com.grenlus.signage.util;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * Todas las fechas del sistema se guardan en UTC y viajan al panel con zona.
 *
 * Las columnas son "timestamp without time zone": guardan una hora sin decir
 * de donde. Antes se llenaban con LocalDateTime.now(), que usa la zona del
 * servidor, y se mandaban al panel tambien sin zona. Railway corre en UTC, asi
 * que una conexion de las 12:00 de Argentina se guardaba como 15:00, y el
 * navegador, al no saber la zona, la mostraba como 15:00 hora local: tres
 * horas de mas.
 *
 * Ahora la hora se toma siempre en UTC, sin importar como este configurado el
 * servidor, y al panel se le manda un Instant ("...Z"). El navegador lo pasa
 * solo a la hora de quien mira. Las filas viejas de produccion ya estaban en
 * UTC, asi que se leen bien sin migrar nada.
 */
public final class Fechas {

    private Fechas() {
    }

    /** La hora actual en UTC, para guardar en la base. */
    public static LocalDateTime ahora() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    /** Una fecha guardada (en UTC) como instante, para mandar al panel. */
    public static Instant instante(LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }
}
