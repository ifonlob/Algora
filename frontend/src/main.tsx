import { createRoot } from 'react-dom/client';
import '@fontsource-variable/manrope/wght.css';
import '@fontsource-variable/jetbrains-mono/wght.css';
import { App } from './App';
import './styles.css';
import './learning.css';

createRoot(document.getElementById('root')!).render(<App />);
