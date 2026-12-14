/**
 * Convierte una fecha que manda el backend en un Date.
 *
 * El backend guarda y manda las fechas en UTC. Desde el arreglo de la hora las
 * manda con zona ("...Z"), pero las versiones anteriores las mandaban sin
 * zona, y el navegador las tomaba como hora local: se veian 3 horas
 * adelantadas en Argentina. Si la fecha llega sin zona, se la marca como UTC,
 * asi el panel muestra bien la hora sea cual sea la version del backend.
 */
export function aFecha(fecha: string): Date {
  const tieneZona = /(Z|[+-]\d{2}:?\d{2})$/.test(fecha);
  return new Date(tieneZona ? fecha : `${fecha}Z`);
}

/**
 * Fecha y hora en formato de 24 horas, por ejemplo "14/12/2026, 20:30:10".
 *
 * Se fuerza el formato de 24 horas porque, para "es-AR", los navegadores
 * actuales usan 12 horas sin "a. m./p. m.": las 20:30 se mostraban como
 * "08:30" y no se distinguian de las 8 de la mañana.
 */
export function formatearFechaHora(fecha: string): string {
  return aFecha(fecha).toLocaleString("es-AR", { hourCycle: "h23" });
}
