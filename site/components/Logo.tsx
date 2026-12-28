import { cells } from "@/lib/pixels";

/** Logo ReBoy : le « R » en pixels de l'icône de l'appli. */
export function Logo() {
  return (
    <svg className="logo" viewBox="0 0 5 7" shapeRendering="crispEdges" aria-hidden="true">
      {cells("R").map(({ x, y }) => (
        <rect key={`${x}-${y}`} x={x} y={y} width="1" height="1" />
      ))}
    </svg>
  );
}
