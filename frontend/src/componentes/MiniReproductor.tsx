import { useEffect, useRef, useState } from "react";
import { api } from "../api/cliente";
import type { ItemPlaylist } from "../api/tipos";
import { descargarProtegido } from "../hooks/useArchivoProtegido";

interface Props {
  playlistId: number | null;
  /** Si la pantalla está apagada, la vista previa muestra negro, como la TV. */
  encendida: boolean;
}

/**
 * Vista previa de lo que muestra una pantalla, dentro de la tabla.
 *
 * Arranca en reposo y reproduce solo al pasar el mouse o hacer clic. Hay una
 * por fila: si todas descargaran y reprodujeran a la vez, una sucursal con
 * diez TVs haría bajar al navegador diez videos completos y correrlos juntos.
 */
export default function MiniReproductor({ playlistId, encendida }: Props) {
  const [items, setItems] = useState<ItemPlaylist[]>([]);
  const [indice, setIndice] = useState(0);
  const [error, setError] = useState(false);
  const [activo, setActivo] = useState(false);
  const firma = useRef("");

  useEffect(() => {
    if (playlistId === null) {
      setItems([]);
      setIndice(0);
      firma.current = "";
      return;
    }

    let vigente = true;

    async function cargar() {
      try {
        const datos = await api.get<ItemPlaylist[]>(
          `/api/playlist-contenidos/playlist/${playlistId}`,
        );
        if (!vigente) return;

        const ordenados = [...datos].sort((a, b) => a.orden - b.orden);

        // Solo se vuelve al principio si la playlist cambió de verdad. Antes
        // cada recarga reiniciaba el índice, y como se recarga cada 30
        // segundos, una playlist más larga nunca pasaba de sus primeros
        // contenidos.
        const nuevaFirma = ordenados
          .map((i) => `${i.id}:${i.orden}:${i.duracionVisualizacion ?? ""}`)
          .join("|");
        if (nuevaFirma !== firma.current) {
          firma.current = nuevaFirma;
          setItems(ordenados);
          setIndice(0);
        }
        setError(false);
      } catch {
        if (!vigente) return;
        setError(true);
        setItems([]);
        firma.current = "";
      }
    }

    cargar();

    // Se refresca solo mientras se está mirando: en reposo alcanza con la
    // carga inicial, y así no hay una consulta cada 30 segundos por fila.
    const intervalo = activo ? window.setInterval(cargar, 30000) : undefined;

    return () => {
      vigente = false;
      if (intervalo) window.clearInterval(intervalo);
    };
  }, [playlistId, activo]);

  const eventos = {
    onMouseEnter: () => setActivo(true),
    onMouseLeave: () => setActivo(false),
    // En pantallas táctiles no hay hover: el clic alterna.
    onClick: () => setActivo((a) => !a),
    title: activo ? "" : "Pasá el mouse para reproducir",
  };

  if (!encendida) {
    return (
      <div className="mini-reproductor mini-reproductor-vacio mini-reproductor-apagada">
        <span>Apagada</span>
      </div>
    );
  }

  if (playlistId === null) {
    return (
      <div className="mini-reproductor mini-reproductor-vacio">
        <span>Sin playlist</span>
      </div>
    );
  }

  if (error) {
    return (
      <div className="mini-reproductor mini-reproductor-error">
        <span>No se pudo cargar</span>
      </div>
    );
  }

  if (items.length === 0) {
    return (
      <div className="mini-reproductor mini-reproductor-vacio">
        <span>Playlist vacía</span>
      </div>
    );
  }

  const item = items[Math.min(indice, items.length - 1)];

  return (
    <div className="mini-reproductor mini-reproductor-interactivo" {...eventos}>
      {activo ? (
        <Escenario
          items={items}
          indice={Math.min(indice, items.length - 1)}
          onTerminar={() => setIndice((actual) => (actual + 1) % items.length)}
        />
      ) : (
        // En reposo no se descarga nada: solo se muestra qué hay.
        <div className="mini-medio mini-medio-cargando mini-reposo">▶</div>
      )}

      <div className="mini-reproductor-info">
        <span>
          {Math.min(indice, items.length - 1) + 1}/{items.length}
        </span>
        <span>{item.contenidoNombre}</span>
      </div>
    </div>
  );
}

/** Lo que dura el fundido entre un contenido y el siguiente (igual que en el CSS). */
const FUNDIDO_MS = 600;

/**
 * Reproduce la playlist con fundidos, como la TV.
 *
 * Antes cada contenido se desmontaba y el siguiente empezaba a bajarse recién
 * cuando le tocaba: entre uno y otro quedaba un "Cargando…" y un salto. Ahora
 * el siguiente se baja mientras se muestra el actual, los dos están montados
 * uno encima del otro, y el cambio es solo una transición de opacidad. El
 * anterior sigue montado lo que dura el fundido, para que se vea salir.
 */
function Escenario({
  items,
  indice,
  onTerminar,
}: {
  items: ItemPlaylist[];
  indice: number;
  onTerminar: () => void;
}) {
  const terminar = useRef(onTerminar);
  terminar.current = onTerminar;

  const siguiente = (indice + 1) % items.length;
  // Al avanzar, el que se iba queda montado hasta que termine de desvanecerse.
  // Se calcula en el mismo render en que cambia el índice: con un efecto
  // llegaba un render tarde, y en ese render el anterior ya no figuraba entre
  // los necesarios, así que se liberaba su archivo y desaparecía de golpe.
  const [seguimiento, setSeguimiento] = useState<{ actual: number; previo: number | null }>(
    { actual: indice, previo: null },
  );
  if (seguimiento.actual !== indice) {
    setSeguimiento({ actual: indice, previo: seguimiento.actual });
  }
  const previo = seguimiento.actual === indice ? seguimiento.previo : seguimiento.actual;

  useEffect(() => {
    const t = window.setTimeout(
      () => setSeguimiento((s) => ({ ...s, previo: null })),
      FUNDIDO_MS + 100,
    );
    return () => window.clearTimeout(t);
  }, [indice]);

  const necesarios = [...new Set([previo, indice, siguiente])].filter(
    (i): i is number => i !== null && i < items.length,
  );
  const { urls, fallidas } = useArchivos(necesarios.map((i) => items[i].url));

  const actual = items[indice];
  const urlActual = urls[actual.url];
  const fallo = fallidas.has(actual.url);

  // Una imagen no termina sola: se le cuenta el tiempo desde que está lista.
  useEffect(() => {
    if (!urlActual || actual.tipo !== "IMAGEN") return;
    const segundos = actual.duracionVisualizacion ?? 10;
    const t = window.setTimeout(() => terminar.current(), segundos * 1000);
    return () => window.clearTimeout(t);
  }, [urlActual, actual.tipo, actual.duracionVisualizacion, indice]);

  // Un archivo que no baja se saltea, en vez de trabar la vista previa en él.
  useEffect(() => {
    if (!fallo || items.length < 2) return;
    const t = window.setTimeout(() => terminar.current(), 2000);
    return () => window.clearTimeout(t);
  }, [fallo, items.length, indice]);

  if (fallo && items.length < 2) {
    return <div className="mini-medio mini-medio-error">No se pudo cargar</div>;
  }

  // Mientras baja el actual se sigue viendo el anterior, sin negro en el medio.
  const visible = urlActual ? indice : previo;
  const hayAlgo = necesarios.some((i) => urls[items[i].url]);

  return (
    <div className="mini-escenario">
      {!hayAlgo && <div className="mini-medio mini-medio-cargando">Cargando…</div>}
      {necesarios.map((i) => {
        const it = items[i];
        const url = urls[it.url];
        if (!url) return null;
        const clase = `mini-medio${i === visible ? " visible" : ""}`;
        return it.tipo === "VIDEO" ? (
          <CapaVideo
            key={it.id}
            url={url}
            clase={clase}
            activo={i === indice}
            bucle={items.length === 1}
            onTerminar={() => terminar.current()}
          />
        ) : (
          <img key={it.id} className={clase} src={url} alt={it.contenidoNombre} />
        );
      })}
    </div>
  );
}

/**
 * Un video ya cargado que arranca de cero al tocarle y se pausa al irse, así
 * se desvanece congelado en su último cuadro en vez de seguir corriendo.
 */
function CapaVideo({
  url,
  clase,
  activo,
  bucle,
  onTerminar,
}: {
  url: string;
  clase: string;
  activo: boolean;
  bucle: boolean;
  onTerminar: () => void;
}) {
  const ref = useRef<HTMLVideoElement>(null);

  useEffect(() => {
    const video = ref.current;
    if (!video) return;
    if (activo) {
      video.currentTime = 0;
      video.play().catch(() => undefined);
    } else {
      video.pause();
    }
  }, [activo]);

  return (
    <video
      ref={ref}
      className={clase}
      src={url}
      muted
      playsInline
      preload="auto"
      loop={bucle}
      onEnded={() => activo && onTerminar()}
    />
  );
}

/**
 * Mantiene en memoria solo los archivos pedidos (anterior, actual y
 * siguiente). Los demás se liberan: una playlist de varios videos entera en
 * memoria pesaría cientos de MB en el navegador.
 */
function useArchivos(rutas: string[]) {
  const [urls, setUrls] = useState<Record<string, string>>({});
  const [fallidas, setFallidas] = useState<Set<string>>(new Set());
  const cache = useRef(new Map<string, string>());
  const pedidas = useRef(new Set<string>());
  const clave = rutas.join("|");

  useEffect(() => {
    const pedidasAhora = new Set(clave.split("|").filter(Boolean));

    for (const [ruta, url] of cache.current) {
      if (!pedidasAhora.has(ruta)) {
        URL.revokeObjectURL(url);
        cache.current.delete(ruta);
        pedidas.current.delete(ruta);
      }
    }

    for (const ruta of pedidasAhora) {
      if (pedidas.current.has(ruta)) continue;
      pedidas.current.add(ruta);
      descargarProtegido(ruta)
        .then((url) => {
          if (!pedidas.current.has(ruta)) {
            URL.revokeObjectURL(url);
            return;
          }
          cache.current.set(ruta, url);
          setUrls(Object.fromEntries(cache.current));
        })
        .catch(() => {
          pedidas.current.delete(ruta);
          setFallidas((previas) => new Set(previas).add(ruta));
        });
    }

    setUrls(Object.fromEntries(cache.current));
  }, [clave]);

  // Al dejar de mirar la vista previa se libera todo.
  useEffect(() => {
    const enMemoria = cache.current;
    const enCurso = pedidas.current;
    return () => {
      for (const url of enMemoria.values()) URL.revokeObjectURL(url);
      enMemoria.clear();
      enCurso.clear();
    };
  }, []);

  return { urls, fallidas };
}
