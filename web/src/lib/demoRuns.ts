import type { DemoScenarioRun } from "../api/types";

const key = (scenarioId: string) => `demo-run:${scenarioId}`;

/** The last run of a scenario survives navigation within the tab (H21 п.6). Storage may be unavailable. */
export function loadDemoRun(scenarioId: string): DemoScenarioRun | null {
  try {
    const raw = window.sessionStorage.getItem(key(scenarioId));
    return raw ? (JSON.parse(raw) as DemoScenarioRun) : null;
  } catch {
    return null;
  }
}

export function saveDemoRun(scenarioId: string, run: DemoScenarioRun): void {
  try {
    window.sessionStorage.setItem(key(scenarioId), JSON.stringify(run));
  } catch {
    /* ignore: the page just forgets the run on navigation */
  }
}

export function clearDemoRuns(): void {
  try {
    Object.keys(window.sessionStorage)
      .filter((k) => k.startsWith("demo-run:"))
      .forEach((k) => window.sessionStorage.removeItem(k));
  } catch {
    /* ignore */
  }
}
