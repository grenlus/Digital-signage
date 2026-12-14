import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";

/**
 * Ventana de "¿Estás seguro?" antes de eliminar o dar de baja algo.
 *
 * Reemplaza a window.confirm: ese cartel lo dibuja el navegador, se ve distinto
 * en cada uno, y algunos navegadores de celular (los que abren links dentro de
 * otra app) ni lo muestran. Esta ventana es parte del panel y se ve igual en
 * todos lados.
 *
 * Uso: const confirmar = useConfirmar();
 *      if (!(await confirmar({ titulo, mensaje }))) return;
 */
export interface OpcionesConfirmacion {
  titulo: string;
  mensaje: string;
  /** Texto del boton que confirma. Por defecto "Sí, eliminar". */
  textoConfirmar?: string;
}

type Confirmar = (opciones: OpcionesConfirmacion) => Promise<boolean>;

const ContextoConfirmacion = createContext<Confirmar | null>(null);

export function useConfirmar(): Confirmar {
  const confirmar = useContext(ContextoConfirmacion);
  if (!confirmar) throw new Error("useConfirmar necesita estar dentro de ProveedorConfirmacion");
  return confirmar;
}

interface Pendiente extends OpcionesConfirmacion {
  responder: (confirmado: boolean) => void;
}

export function ProveedorConfirmacion({ children }: { children: ReactNode }) {
  const [pendiente, setPendiente] = useState<Pendiente | null>(null);

  const confirmar = useCallback<Confirmar>(
    (opciones) =>
      new Promise<boolean>((resolver) => {
        setPendiente({ ...opciones, responder: resolver });
      }),
    [],
  );

  function cerrar(confirmado: boolean) {
    pendiente?.responder(confirmado);
    setPendiente(null);
  }

  return (
    <ContextoConfirmacion.Provider value={confirmar}>
      {children}
      {pendiente && <Ventana {...pendiente} onCerrar={cerrar} />}
    </ContextoConfirmacion.Provider>
  );
}

function Ventana({
  titulo,
  mensaje,
  textoConfirmar = "Sí, eliminar",
  onCerrar,
}: OpcionesConfirmacion & { onCerrar: (confirmado: boolean) => void }) {
  const botonCancelar = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    // El foco arranca en Cancelar: un Enter apurado no borra nada.
    botonCancelar.current?.focus();
    function alPresionar(e: KeyboardEvent) {
      if (e.key === "Escape") onCerrar(false);
    }
    window.addEventListener("keydown", alPresionar);
    return () => window.removeEventListener("keydown", alPresionar);
  }, [onCerrar]);

  return (
    <div className="fondo-modal" onClick={() => onCerrar(false)}>
      <div
        className="modal confirmacion"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby="confirmacion-titulo"
        onClick={(e) => e.stopPropagation()}
      >
        <h2 id="confirmacion-titulo">{titulo}</h2>
        <p>{mensaje}</p>
        <div className="fila-form botones-confirmacion">
          <button ref={botonCancelar} className="secundario" onClick={() => onCerrar(false)}>
            Cancelar
          </button>
          <button className="peligro-lleno" onClick={() => onCerrar(true)}>
            {textoConfirmar}
          </button>
        </div>
      </div>
    </div>
  );
}
