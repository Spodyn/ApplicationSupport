/**
 * Decorative sign-in artwork: message sources flowing into the shared inbox and
 * out to the team. It carries no data and is hidden from assistive technology.
 * Motion stops under prefers-reduced-motion (see .usi-flow and .usi-packets).
 */
const routes = [
  { path: "M0 96 H 300 V 406 H 560", flowing: true, duration: "3.20s", begin: "0.0s" },
  { path: "M0 216 H 324 V 406 H 560", flowing: false, duration: "3.55s", begin: "0.5s" },
  { path: "M0 336 H 348 V 406 H 560", flowing: true, duration: "3.90s", begin: "1.0s" },
  { path: "M0 456 H 372 V 406 H 560", flowing: false, duration: "4.25s", begin: "1.5s" },
  { path: "M0 576 H 396 V 406 H 560", flowing: true, duration: "4.60s", begin: "2.0s" },
  { path: "M0 696 H 420 V 406 H 560", flowing: false, duration: "4.95s", begin: "2.5s" },
  { path: "M880 406 H 1040 V 150 H 1440", flowing: false, duration: "3.00s", begin: "0.3s" },
  { path: "M880 406 H 1068 V 300 H 1440", flowing: true, duration: "3.40s", begin: "0.9s" },
  { path: "M880 406 H 1096 V 512 H 1440", flowing: false, duration: "3.80s", begin: "1.5s" },
  { path: "M880 406 H 1124 V 662 H 1440", flowing: true, duration: "4.20s", begin: "2.1s" },
] as const

const sources: { y: number; color?: string; paths: string[] }[] = [
  { y: 200, color: "var(--usi-teams)", paths: ["M18 21a8 8 0 0 0-16 0", "M22 20c0-3.37-2-6.5-4-8a5 5 0 0 0-.45-8.3"] },
  { y: 320, color: "var(--usi-telegram)", paths: ["M14.536 21.686a.5.5 0 0 0 .937-.024l6.5-19a.496.496 0 0 0-.635-.635l-19 6.5a.5.5 0 0 0-.024.937l7.93 3.18a2 2 0 0 1 1.112 1.11z", "m21.854 2.147-10.94 10.939"] },
  { y: 440, color: "#25D366", paths: ["M13.832 16.568a1 1 0 0 0 1.213-.303l.355-.465A2 2 0 0 1 17 15h3a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2A18 18 0 0 1 2 4a2 2 0 0 1 2-2h3a2 2 0 0 1 2 2v3a2 2 0 0 1-.8 1.6l-.468.351a1 1 0 0 0-.292 1.233 14 14 0 0 0 6.392 6.384"] },
  { y: 560, color: "#0A84FF", paths: ["M2.992 16.342a2 2 0 0 1 .094 1.167l-1.065 3.29a1 1 0 0 0 1.236 1.168l3.413-.998a2 2 0 0 1 1.099.092 10 10 0 1 0-4.777-4.719"] },
  { y: 680, color: "#5865F2", paths: ["M3 11h3a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-5Zm0 0a9 9 0 1 1 18 0m0 0v5a2 2 0 0 1-2 2h-1a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2h3Z", "M21 16v2a4 4 0 0 1-4 4h-5"] },
]

const teammates = [
  { initials: "DG", y: 150 },
  { initials: "TU", y: 300 },
  { initials: "HS", y: 512 },
  { initials: "KF", y: 662 },
]

export function ConnectionFlow() {
  return (
    <svg aria-hidden="true" focusable="false" data-connection-flow viewBox="0 0 1440 812" preserveAspectRatio="xMidYMid slice"
      className="pointer-events-none absolute inset-0 size-full">
      <defs>
        <pattern id="usi-dots" width="24" height="24" patternUnits="userSpaceOnUse">
          <circle cx="2" cy="2" r="1" style={{ fill: "var(--usi-faint)" }} />
        </pattern>
        <radialGradient id="usi-glow">
          <stop offset="0" style={{ stopColor: "var(--usi-glow)" }} />
          <stop offset="1" stopOpacity="0" style={{ stopColor: "var(--usi-glow)" }} />
        </radialGradient>
      </defs>
      <rect width="1440" height="812" fill="url(#usi-dots)" />
      <ellipse cx="720" cy="406" rx="420" ry="300" fill="url(#usi-glow)" />
      <g>
        {routes.map((route) => (
          <path key={route.path} d={route.path} className={route.flowing ? "usi-flow" : undefined}
            style={{ fill: "none", stroke: route.flowing ? "var(--usi-line)" : "var(--usi-faint)", strokeWidth: 1.25 }} />
        ))}
      </g>
      <g className="usi-packets">
        {routes.map((route) => (
          <circle key={route.path} r="3" style={{ fill: "var(--usi-ac)" }}>
            <animateMotion dur={route.duration} begin={route.begin} repeatCount="indefinite" path={route.path} />
          </circle>
        ))}
      </g>
      <rect x="130" y="80" width="32" height="32" rx="8" style={{ fill: "var(--usi-card)", stroke: "var(--usi-bd2)" }} />
      <rect x="139" y="89" width="6.5" height="6.5" rx="1.6" fill="#36C5F0" />
      <rect x="147" y="89" width="6.5" height="6.5" rx="1.6" fill="#2EB67D" />
      <rect x="139" y="97" width="6.5" height="6.5" rx="1.6" fill="#E01E5A" />
      <rect x="147" y="97" width="6.5" height="6.5" rx="1.6" fill="#ECB22E" />
      {sources.map((source) => (
        <g key={source.y}>
          <rect x="130" y={source.y} width="32" height="32" rx="8" style={{ fill: "var(--usi-card)", stroke: "var(--usi-bd2)" }} />
          <g transform={`translate(137 ${source.y + 7}) scale(0.75)`}
            style={{ fill: "none", stroke: source.color, strokeWidth: 2.2, strokeLinecap: "round", strokeLinejoin: "round" }}>
            {source.paths.map((path) => <path key={path} d={path} />)}
            {source.y === 200 && <circle cx="10" cy="8" r="5" />}
          </g>
        </g>
      ))}
      {teammates.map((person) => (
        <g key={person.initials}>
          <circle cx="1296" cy={person.y} r="16" style={{ fill: "var(--usi-soft)", stroke: "var(--usi-bd2)" }} />
          <text x="1296" y={person.y + 4} textAnchor="middle" style={{ font: "600 11px var(--usi-font)", fill: "var(--usi-softink)" }}>{person.initials}</text>
        </g>
      ))}
    </svg>
  )
}
