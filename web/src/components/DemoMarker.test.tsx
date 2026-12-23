import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { DemoMarker } from "./DemoMarker";

describe("H22 demo marker", () => {
  it("shows «Создано демо-сценарием» for a scenario task", () => {
    render(<DemoMarker task={{ demoScenario: "LOST_RESPONSE" }} />);
    expect(screen.getByTestId("demo-marker")).toHaveTextContent("Создано демо-сценарием: потеря ответа после исполнения");
  });
  it("shows a small tag in compact mode", () => {
    render(<DemoMarker task={{ demoScenario: "DELAYED_RESULT" }} compact />);
    expect(screen.getByTestId("demo-marker")).toHaveTextContent("демо");
  });
  it("renders nothing for an ordinary task", () => {
    const { container } = render(<DemoMarker task={{ demoScenario: null }} />);
    expect(container).toBeEmptyDOMElement();
  });
});
