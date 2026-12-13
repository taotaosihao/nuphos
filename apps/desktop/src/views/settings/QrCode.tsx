import { encode } from 'uqr'

export function QrCode({ text, label }: { text: string; label: string }) {
  const { size, data } = encode(text, { border: 2 })

  return (
    <svg
      viewBox={`0 0 ${String(size)} ${String(size)}`}
      className="h-[144px] w-[144px] shrink-0 rounded-md bg-white"
      shapeRendering="crispEdges"
      role="img"
      aria-label={label}
      fill="black"
    >
      {data.flatMap((row, y) =>
        row.map((dark, x) =>
          dark ? <rect key={`${String(x)}-${String(y)}`} x={x} y={y} width={1} height={1} /> : null,
        ),
      )}
    </svg>
  )
}
