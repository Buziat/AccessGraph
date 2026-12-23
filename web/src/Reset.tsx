import { useEffect, useRef, useState } from 'react';
import * as api from './api';

type Props = { simulation: string; onClose: () => void; onDone: () => void };

/** Asks before everything the visitor changed is lost. */
export function Reset({ simulation, onClose, onDone }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string>();

  useEffect(() => dialog.current?.showModal(), []);

  async function reset() {
    setSaving(true);
    try {
      await api.reset(simulation);
      dialog.current?.close();
      onDone();
    } catch (e) {
      setError((e as Error).message);
      setSaving(false);
    }
  }

  return (
    <dialog ref={dialog} className="small" aria-labelledby="reset" onClose={onClose}>
      <h2 id="reset">Reset the company?</h2>
      <p>This puts the original Buziat Industries back. Every change you made is lost, and you can’t undo this.</p>
      {error && (
        <p className="missing" role="alert">
          {error}
        </p>
      )}
      <div className="actions">
        <button autoFocus onClick={() => dialog.current?.close()}>
          Cancel
        </button>
        <button className="danger" disabled={saving} onClick={reset}>
          Reset
        </button>
      </div>
    </dialog>
  );
}
