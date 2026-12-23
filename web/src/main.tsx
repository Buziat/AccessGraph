import { createRoot } from 'react-dom/client';
import { openSimulation } from './api';
import { App } from './App';
import './styles.css';

const root = createRoot(document.getElementById('root')!);

try {
  const { id, people } = await openSimulation();
  root.render(<App simulation={id} people={people} />);
} catch (error) {
  root.render(
    <main className="message">
      <h1>AccessGraph is not available</h1>
      <p>{error instanceof Error ? error.message : String(error)}</p>
      <button onClick={() => location.reload()}>Try again</button>
    </main>,
  );
}
