import { cells } from "@/lib/pixels";

const SIZE = 9.2;
const DEPTH = 2.8;

/** Le fond animé du mode ReBoy : le mot se construit cube par cube, une seule fois. */
export function CubeWord({ word, label }: { word: string; label?: string }) {
  return (
    <svg className="cubes" viewBox={`0 -3 ${word.length * 60 - 7} 73`} role={label ? "img" : undefined} aria-label={label} aria-hidden={!label}>
      {cells(word).map(({ x, y }, i) => (
        <g key={`${x}-${y}`} transform={`translate(${x * 10} ${y * 10})`}>
          <g className="cube" style={{ animationDelay: `${i * 18}ms` }}>
            <path className="cube-top" d={`M0 0l${DEPTH}-${DEPTH}h${SIZE}l-${DEPTH} ${DEPTH}z`} />
            <path className="cube-side" d={`M${SIZE} 0l${DEPTH}-${DEPTH}v${SIZE}l-${DEPTH} ${DEPTH}z`} />
            <path d={`M0 0h${SIZE}v${SIZE}h-${SIZE}z`} />
          </g>
        </g>
      ))}
    </svg>
  );
}
