import React, { useEffect, useRef } from 'react';
import { retroAudioEngine } from '../audio/retroAudioEngine';

interface AmberVuMeterProps {
  isPlaying: boolean;
  nightBrightness: number; // 0.18 to 1.0
}

interface SingleMeterProps {
  channel: 'L' | 'R';
  needleRef: React.RefObject<SVGGElement | null>;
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
  const glowAlpha = 0.25 + nightBrightness * 0.75;

  const normalArcPath = describeArc(CX, CY, ARC_R, START_ANGLE, ZERO_ANGLE);
  const overloadArcPath = describeArc(CX, CY, ARC_R, ZERO_ANGLE, END_ANGLE);
  const overloadOuterArcPath = describeArc(CX, CY, ARC_R + 4, ZERO_ANGLE, END_ANGLE);
  const innerGuideArcPath = describeArc(CX, CY, ARC_R - 12, START_ANGLE, END_ANGLE);

  return (
    <div
      className="relative flex-1 rounded-md border border-[#2c3038] bg-[#090a0d] p-1.5 overflow-hidden shadow-inner"
      style={{
        boxShadow: `inset 0 2px 14px rgba(0,0,0,0.92), 0 0 ${Math.round(18 * nightBrightness)}px rgba(255, 176, 0, ${0.14 * nightBrightness})`,
      }}
    >
      {/* Warm incandescent amber dial window */}
      <div
        className="relative w-full h-32 sm:h-36 rounded-sm overflow-hidden border border-black/85"
        style={{
          background: `radial-gradient(ellipse at 50% 94%, rgba(255, 190, 38, ${0.96 * glowAlpha}) 0%, rgba(226, 138, 14, ${0.9 * glowAlpha}) 55%, rgba(108, 60, 8, ${0.94 * glowAlpha}) 92%, rgba(32, 18, 4, 0.98) 100%)`,
        }}
      >
        {/* Subtle tungsten lamp hotspot at top-center */}
        <div
          className="pointer-events-none absolute inset-x-8 -top-3 h-7 rounded-full blur-md"
          style={{
            background: `rgba(255, 228, 140, ${0.52 * glowAlpha})`,
          }}
        />

        {/* Floating corner Channel label & Peak LED so SVG uses 100% of container height */}
        <span className="pointer-events-none absolute top-1.5 left-2 z-10 font-display text-[11px] font-bold tracking-widest text-[#231403]/90">
          CH-{channel}
        </span>
        <div className="pointer-events-none absolute top-1.5 right-2 z-10 flex items-center gap-1">
          <span className="font-mono-tech text-[9px] font-bold text-[#3b1502]/85">PEAK</span>
          <span
            ref={peakRef}
            className="inline-block w-2 h-2 rounded-full bg-[#361105] transition-colors duration-75"
          />
        </div>

        {/* Full-container concentric SVG VU Gauge */}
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
            stroke="#362107"
            strokeWidth="0.9"
            strokeOpacity="0.45"
          />

          {/* Main Concentric Scale Arcs (-20 to 0 dB black, 0 to +3 dB red) */}
          <path
            d={normalArcPath}
            fill="none"
            stroke="#1e1204"
            strokeWidth="2.4"
            strokeLinecap="butt"
          />
          <path
            d={overloadArcPath}
            fill="none"
            stroke="#b91c1c"
            strokeWidth="3"
            strokeLinecap="butt"
          />
          <path
            d={overloadOuterArcPath}
            fill="none"
            stroke="#b91c1c"
            strokeWidth="1.6"
            strokeLinecap="butt"
            strokeOpacity="0.85"
          />

          {/* Fine Minor Sub-Ticks */}
          {MINOR_TICK_ANGLES.map((angle) => {
            const p1 = polarPoint(CX, CY, ARC_R - 4.5, angle);
            const p2 = polarPoint(CX, CY, ARC_R + 1.5, angle);
            const isRed = angle > ZERO_ANGLE;
            return (
              <line
                key={angle}
                x1={p1.x}
                y1={p1.y}
                x2={p2.x}
                y2={p2.y}
                stroke={isRed ? '#991b1b' : '#2a1906'}
                strokeWidth="1.1"
                strokeOpacity="0.75"
              />
            );
          })}

          {/* Major Scale Ticks & dB Labels */}
          {MAJOR_TICKS.map((t) => {
            const p1 = polarPoint(CX, CY, ARC_R - 8, t.angle);
            const p2 = polarPoint(CX, CY, ARC_R + 3.5, t.angle);
            const pt = polarPoint(CX, CY, ARC_R - 19, t.angle);

            return (
              <g key={t.label}>
                <line
                  x1={p1.x}
                  y1={p1.y}
                  x2={p2.x}
                  y2={p2.y}
                  stroke={t.red ? '#991b1b' : '#1b1004'}
                  strokeWidth={t.label === '0' ? '2.4' : '1.6'}
                />
                <text
                  x={pt.x}
                  y={pt.y}
                  textAnchor="middle"
                  dominantBaseline="middle"
                  fill={t.red ? '#8b1111' : '#231404'}
                  fontSize="9"
                  fontWeight="700"
                  fontFamily="JetBrains Mono, monospace"
                >
                  {t.label}
                </text>
              </g>
            );
          })}

          {/* Center VU dB Mark */}
          <text
            x={CX}
            y="84"
            textAnchor="middle"
            fill="#362007"
            fillOpacity="0.8"
            fontSize="9.5"
            fontWeight="700"
            fontFamily="Chakra Petch, sans-serif"
            letterSpacing="1.8"
          >
            VU · dB
          </text>

          {/* Moving Coil Needle */}
          <g
            ref={needleRef}
            transform={`rotate(${START_ANGLE} ${CX} ${CY})`}
          >
            <line
              x1={CX + 1.5}
              y1={CY}
              x2={CX + 1.5}
              y2={CY - ARC_R - 4}
              stroke="rgba(0,0,0,0.28)"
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
              stroke="#991b1b"
              strokeWidth="2.1"
              strokeLinecap="round"
            />
          </g>

          {/* Bottom Pivot Housing Cap */}
          <circle cx={CX} cy={CY - 4} r="14" fill="#181a1f" stroke="#3b404b" strokeWidth="1.5" />
          <circle cx={CX} cy={CY - 4} r="5.5" fill="#0b0c0f" />
        </svg>

        {/* Glass reflection glaze */}
        <div
          className="pointer-events-none absolute inset-0"
          style={{
            background: 'linear-gradient(155deg, rgba(255,255,255,0.16) 0%, rgba(255,255,255,0.03) 34%, transparent 45%)',
          }}
        />
      </div>
    </div>
  );
};

export const AmberVuMeter: React.FC<AmberVuMeterProps> = ({ isPlaying, nightBrightness }) => {
  const needleLRef = useRef<SVGGElement>(null);
  const needleRRef = useRef<SVGGElement>(null);
  const peakLRef = useRef<HTMLSpanElement>(null);
  const peakRRef = useRef<HTMLSpanElement>(null);

  useEffect(() => {
    let rafId = 0;
    let active = true;

    const updateNeedles = () => {
      if (!active) return;
      const { leftNorm, rightNorm, leftPeak, rightPeak } = retroAudioEngine.getStereoVuLevels();

      const span = END_ANGLE - START_ANGLE;
      const angleL = START_ANGLE + Math.min(1.06, leftNorm) * (span / 1.06);
      const angleR = START_ANGLE + Math.min(1.06, rightNorm) * (span / 1.06);

      if (needleLRef.current) {
        needleLRef.current.setAttribute('transform', `rotate(${angleL.toFixed(2)} ${CX} ${CY})`);
      }
      if (needleRRef.current) {
        needleRRef.current.setAttribute('transform', `rotate(${angleR.toFixed(2)} ${CX} ${CY})`);
      }
      if (peakLRef.current) {
        peakLRef.current.style.backgroundColor = leftPeak ? '#ef4444' : '#361105';
        peakLRef.current.style.boxShadow = leftPeak ? '0 0 8px #ef4444' : 'none';
      }
      if (peakRRef.current) {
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
