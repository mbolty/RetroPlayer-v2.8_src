import React, { useEffect, useRef } from 'react';
import { retroAudioEngine } from '../audio/retroAudioEngine';

interface AmberVuMeterProps {
  isPlaying: boolean;
  nightBrightness: number; // 0.18 to 1.0
}

interface SingleMeterProps {
  channel: 'L' | 'R';
  needleRef: React.RefObject<SVGSVGElement | null>;
  peakRef: React.RefObject<HTMLSpanElement | null>;
  nightBrightness: number;
}

const CX = 120;
const CY = 126;
const ARC_R = 108;
const START_ANGLE = -50;
const ZERO_ANGLE = 14;
const END_ANGLE = 50;

function polarPoint(cx: number, cy: number, r: number, angleDeg: number) {
  const rad = ((angleDeg - 90) * Math.PI) / 180;
  return {
    x: cx + r * Math.cos(rad),
    y: cy + r * Math.sin(rad),
  };
}

function describeArc(cx: number, cy: number, r: number, startAngle: number, endAngle: number): string {
  const start = polarPoint(cx, cy, r, startAngle);
  const end = polarPoint(cx, cy, r, endAngle);
  const largeArcFlag = endAngle - startAngle <= 180 ? '0' : '1';
  return `M ${start.x.toFixed(2)} ${start.y.toFixed(2)} A ${r} ${r} 0 ${largeArcFlag} 1 ${end.x.toFixed(2)} ${end.y.toFixed(2)}`;
}

const MAJOR_TICKS = [
  { angle: -50, label: '-20', red: false },
  { angle: -35, label: '-10', red: false },
  { angle: -23, label: '-7', red: false },
  { angle: -11, label: '-5', red: false },
  { angle: 1.5, label: '-3', red: false },
  { angle: 14, label: '0', red: false },
  { angle: 26, label: '+1', red: true },
  { angle: 38, label: '+2', red: true },
  { angle: 50, label: '+3', red: true },
];

const MINOR_TICK_ANGLES = [-42.5, -29, -17, -4.5, 8, 20, 32, 44];

const SingleVuDial: React.FC<SingleMeterProps> = ({ channel, needleRef, peakRef, nightBrightness }) => {
  const glowAlpha = 0.3 + nightBrightness * 0.7;

  const normalArcPath = describeArc(CX, CY, ARC_R, START_ANGLE, ZERO_ANGLE);
  const overloadArcPath = describeArc(CX, CY, ARC_R, ZERO_ANGLE, END_ANGLE);
  const overloadOuterArcPath = describeArc(CX, CY, ARC_R + 4, ZERO_ANGLE, END_ANGLE);
  const innerGuideArcPath = describeArc(CX, CY, ARC_R - 12, START_ANGLE, END_ANGLE);

  return (
    <div
      className="relative flex-1 rounded-md border border-[#343944] bg-[#111419] p-1 overflow-hidden shadow-[inset_0_2px_8px_rgba(0,0,0,0.9)]"
      style={{
        boxShadow: `inset 0 2px 10px rgba(0,0,0,0.92), 0 0 ${Math.round(14 * nightBrightness)}px rgba(255, 194, 72, ${0.14 * nightBrightness})`,
      }}
    >
      {/* Warm creamy incandescent amber VU dial window */}
      <div
        className="relative w-full h-24 sm:h-28 lg:h-32 rounded-[3px] overflow-hidden border border-[#1b1003]"
        style={{
          background: `radial-gradient(ellipse at 50% 88%, rgba(255, 240, 184, ${0.98 * glowAlpha}) 0%, rgba(248, 198, 92, ${0.95 * glowAlpha}) 44%, rgba(212, 134, 34, ${0.96 * glowAlpha}) 80%, rgba(132, 72, 12, 0.98) 100%)`,
        }}
      >
        {/* Soft inner bezel vignette */}
        <div
          className="pointer-events-none absolute inset-0"
          style={{
            boxShadow: 'inset 0 3px 10px rgba(68, 32, 4, 0.55), inset 0 -2px 6px rgba(68, 32, 4, 0.35)',
          }}
        />

        {/* Minimal corner peak LED */}
        <div className="pointer-events-none absolute top-1.5 right-2 z-20 flex items-center gap-1">
          <span
            ref={peakRef}
            className="inline-block w-2 h-2 rounded-full bg-[#361105] border border-[#2a0e02]/60"
          />
        </div>

        {/* Static Dial Scale Layer (never repainted during needle motion) */}
        <svg
          viewBox="24 6 192 114"
          preserveAspectRatio="xMidYMid meet"
          className="w-full h-full block"
          aria-label={`Medidor VU canal ${channel}`}
        >
          {/* Subtle inner reference arc */}
          <path
            d={innerGuideArcPath}
            fill="none"
            stroke="#3a2005"
            strokeWidth="0.9"
            strokeOpacity="0.4"
          />

          {/* Main Concentric Scale Arcs (-20 to 0 dB black, 0 to +3 dB crimson red) */}
          <path
            d={normalArcPath}
            fill="none"
            stroke="#1b1004"
            strokeWidth="2.4"
            strokeLinecap="butt"
          />
          <path
            d={overloadArcPath}
            fill="none"
            stroke="#c81e1e"
            strokeWidth="3.2"
            strokeLinecap="butt"
          />
          <path
            d={overloadOuterArcPath}
            fill="none"
            stroke="#c81e1e"
            strokeWidth="1.6"
            strokeLinecap="butt"
            strokeOpacity="0.9"
          />

          {/* Fine Minor Sub-Ticks */}
          {MINOR_TICK_ANGLES.map((angle) => {
            const p1 = polarPoint(CX, CY, ARC_R - 5, angle);
            const p2 = polarPoint(CX, CY, ARC_R + 1.5, angle);
            const isRed = angle > ZERO_ANGLE;
            return (
              <line
                key={angle}
                x1={p1.x}
                y1={p1.y}
                x2={p2.x}
                y2={p2.y}
                stroke={isRed ? '#b91c1c' : '#241404'}
                strokeWidth="1.1"
                strokeOpacity="0.8"
              />
            );
          })}

          {/* Major Scale Ticks & dB Labels */}
          {MAJOR_TICKS.map((t) => {
            const p1 = polarPoint(CX, CY, ARC_R - 8.5, t.angle);
            const p2 = polarPoint(CX, CY, ARC_R + 3.5, t.angle);
            const pt = polarPoint(CX, CY, ARC_R - 19, t.angle);

            return (
              <g key={t.label}>
                <line
                  x1={p1.x}
                  y1={p1.y}
                  x2={p2.x}
                  y2={p2.y}
                  stroke={t.red ? '#b91c1c' : '#180e03'}
                  strokeWidth={t.label === '0' ? '2.4' : '1.6'}
                />
                <text
                  x={pt.x}
                  y={pt.y}
                  textAnchor="middle"
                  dominantBaseline="middle"
                  fill={t.red ? '#a31111' : '#1f1103'}
                  fontSize="9"
                  fontWeight="700"
                  fontFamily="JetBrains Mono, monospace"
                >
                  {t.label}
                </text>
              </g>
            );
          })}

          {/* Clean L / R Corner Badges matching vintage analog needles */}
          <text
            x="40"
            y="84"
            textAnchor="middle"
            fill="#291604"
            fontSize="11"
            fontWeight="700"
            fontFamily="Plus Jakarta Sans, sans-serif"
          >
            {channel === 'L' ? 'L' : 'R'}
          </text>

          {/* Center dB Mark */}
          <text
            x={CX}
            y="86"
            textAnchor="middle"
            fill="#2c1905"
            fillOpacity="0.85"
            fontSize="11"
            fontWeight="700"
            fontFamily="Plus Jakarta Sans, sans-serif"
            letterSpacing="0.8"
          >
            dB
          </text>

        </svg>

        {/* Isolated GPU-composited Moving Coil Needle Overlay */}
        <svg
          ref={needleRef}
          viewBox="24 6 192 114"
          preserveAspectRatio="xMidYMid meet"
          className="pointer-events-none absolute inset-0 w-full h-full block"
          style={{ willChange: 'transform' }}
        >
          <g data-needle="1" transform={`rotate(${START_ANGLE} ${CX} ${CY})`}>
            <line
              x1={CX + 1.5}
              y1={CY}
              x2={CX + 1.5}
              y2={CY - ARC_R - 4}
              stroke="rgba(0,0,0,0.26)"
              strokeWidth="2.4"
              strokeLinecap="round"
            />
            <line
              x1={CX}
              y1={CY}
              x2={CX}
              y2={CY - ARC_R - 6}
              stroke="#140c03"
              strokeWidth="2.1"
              strokeLinecap="round"
            />
            <line
              x1={CX}
              y1={CY - ARC_R + 8}
              x2={CX}
              y2={CY - ARC_R - 6}
              stroke="#b91c1c"
              strokeWidth="2.1"
              strokeLinecap="round"
            />
          </g>

          {/* Bottom Pivot Housing Cap */}
          <circle cx={CX} cy={CY - 4} r="13" fill="#181a1f" stroke="#3b404b" strokeWidth="1.5" />
          <circle cx={CX} cy={CY - 4} r="5" fill="#0b0c0f" />
        </svg>

        {/* Subtle curved glass highlight */}
        <div
          className="pointer-events-none absolute inset-0"
          style={{
            background: 'linear-gradient(160deg, rgba(255,255,255,0.22) 0%, rgba(255,255,255,0.04) 30%, transparent 45%)',
          }}
        />
      </div>
    </div>
  );
};

export const AmberVuMeter: React.FC<AmberVuMeterProps> = ({ isPlaying, nightBrightness }) => {
  const needleLRef = useRef<SVGSVGElement>(null);
  const needleRRef = useRef<SVGSVGElement>(null);
  const peakLRef = useRef<HTMLSpanElement>(null);
  const peakRRef = useRef<HTMLSpanElement>(null);

  useEffect(() => {
    let rafId = 0;
    let active = true;
    const gL = needleLRef.current?.querySelector('g[data-needle="1"]') as SVGGElement | null;
    const gR = needleRRef.current?.querySelector('g[data-needle="1"]') as SVGGElement | null;
    let lastAngleL = -999;
    let lastAngleR = -999;
    let lastPeakL: boolean | null = null;
    let lastPeakR: boolean | null = null;

    const updateNeedles = () => {
      if (!active) return;
      const { leftNorm, rightNorm, leftPeak, rightPeak } = retroAudioEngine.getStereoVuLevels();

      const span = END_ANGLE - START_ANGLE;
      const angleL = START_ANGLE + Math.max(0, Math.min(1, leftNorm)) * span;
      const angleR = START_ANGLE + Math.max(0, Math.min(1, rightNorm)) * span;

      if (gL && Math.abs(angleL - lastAngleL) > 0.04) {
        lastAngleL = angleL;
        gL.setAttribute('transform', `rotate(${angleL.toFixed(2)} ${CX} ${CY})`);
      }
      if (gR && Math.abs(angleR - lastAngleR) > 0.04) {
        lastAngleR = angleR;
        gR.setAttribute('transform', `rotate(${angleR.toFixed(2)} ${CX} ${CY})`);
      }
      if (peakLRef.current && leftPeak !== lastPeakL) {
        lastPeakL = leftPeak;
        peakLRef.current.style.backgroundColor = leftPeak ? '#ef4444' : '#361105';
        peakLRef.current.style.boxShadow = leftPeak ? '0 0 8px #ef4444' : 'none';
      }
      if (peakRRef.current && rightPeak !== lastPeakR) {
        lastPeakR = rightPeak;
        peakRRef.current.style.backgroundColor = rightPeak ? '#ef4444' : '#361105';
        peakRRef.current.style.boxShadow = rightPeak ? '0 0 8px #ef4444' : 'none';
      }

      if (isPlaying || leftNorm > 0.002 || rightNorm > 0.002) {
        rafId = requestAnimationFrame(updateNeedles);
      } else {
        rafId = 0;
      }
    };

    rafId = requestAnimationFrame(updateNeedles);
    return () => {
      active = false;
      if (rafId) cancelAnimationFrame(rafId);
    };
  }, [isPlaying]);

  return (
    <div className="flex items-center gap-2.5 w-full">
      <SingleVuDial
        channel="L"
        needleRef={needleLRef}
        peakRef={peakLRef}
        nightBrightness={nightBrightness}
      />
      <SingleVuDial
        channel="R"
        needleRef={needleRRef}
        peakRef={peakRRef}
        nightBrightness={nightBrightness}
      />
    </div>
  );
};
