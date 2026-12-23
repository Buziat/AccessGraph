import { Component, useEffect, useState, type ReactNode } from 'react';

/** Says that something is on its way, but not when it takes only a moment. The free server sleeps when nobody uses it. */
export function Waiting() {
  const [text, setText] = useState('');
  useEffect(() => {
    const timers = [setTimeout(() => setText('Loading…'), 400), setTimeout(() => setText('Still loading. The server may be waking up.'), 6000)];
    return () => timers.forEach(clearTimeout);
  }, []);
  return (
    <p className="waiting" role="status">
      {text}
    </p>
  );
}

/** Says what went wrong and offers another try. */
export function Failed({ message, onRetry }: { message: string; onRetry: () => void }) {
  return (
    <div className="failed" role="alert">
      <p className="error">{message}</p>
      <button onClick={onRetry}>Try again</button>
    </div>
  );
}

/** Without this, one mistake in the page would leave it blank. */
export class Safe extends Component<{ children: ReactNode }, { broken: boolean }> {
  state = { broken: false };
  static getDerivedStateFromError() {
    return { broken: true };
  }
  render() {
    if (!this.state.broken) return this.props.children;
    return (
      <main className="message">
        <h1>Something went wrong</h1>
        <p>Your company is saved.</p>
        <button onClick={() => location.assign('/')}>Back to the start</button>
      </main>
    );
  }
}
