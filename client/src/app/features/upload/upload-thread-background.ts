import { Directive, DestroyRef, ElementRef, NgZone, afterNextRender, inject, input } from '@angular/core';

const HOVER_RADIUS = 120;
const MAX_BEND = 28;
const REST_THRESHOLD = 0.1;
const THREAD_COLORS = ['#008b83', '#246bd1', '#7953c6', '#df6255'];

interface Point {
  x: number;
  y: number;
}

interface ThreadPoint extends Point {
  offsetX: number;
  offsetY: number;
}

interface Strand {
  points: ThreadPoint[];
  stroke: CanvasGradient;
  opacity: number;
  width: number;
}

@Directive({
  selector: 'canvas[uploadThreadBackground]',
  host: {
    style: 'position: fixed; inset: 0; width: 100%; height: 100%; z-index: -1; pointer-events: none;',
  },
})
export class UploadThreadBackground {
  readonly uploadThreadBackground = input.required<HTMLElement>();

  constructor() {
    const canvas = inject<ElementRef<HTMLCanvasElement>>(ElementRef).nativeElement;
    const destroyRef = inject(DestroyRef);
    const zone = inject(NgZone);

    afterNextRender(() => zone.runOutsideAngular(() => {
      const context = canvas.getContext('2d');
      if (!context) return;

      const background = new ThreadBackground(canvas, context, this.uploadThreadBackground());
      destroyRef.onDestroy(() => background.destroy());
    }));
  }
}

class ThreadBackground {
  private readonly listeners = new AbortController();
  private readonly motion = window.matchMedia('(any-hover: hover) and (prefers-reduced-motion: no-preference)');
  private readonly observer = new ResizeObserver(() => this.resize());
  private strands: Strand[] = [];
  private pointer: Point | null = null;
  private width = 0;
  private height = 0;
  private frame = 0;
  private lastFrameTime = 0;

  constructor(
    private readonly canvas: HTMLCanvasElement,
    private readonly context: CanvasRenderingContext2D,
    private readonly content: HTMLElement,
  ) {
    const options = { signal: this.listeners.signal, passive: true };
    window.addEventListener('pointermove', this.trackPointer, options);
    window.addEventListener('pointerout', this.leaveWindow, options);
    window.addEventListener('pointercancel', this.clearPointer, options);
    window.addEventListener('pointerdown', this.clearPointer, options);
    window.addEventListener('blur', this.clearPointer, options);
    window.addEventListener('resize', this.resize, options);
    this.motion.addEventListener('change', this.resize, options);
    this.observer.observe(canvas);
    this.resize();
  }

  destroy() {
    this.listeners.abort();
    this.observer.disconnect();
    cancelAnimationFrame(this.frame);
  }

  private readonly resize = () => {
    cancelAnimationFrame(this.frame);
    this.frame = 0;
    this.lastFrameTime = 0;
    this.pointer = null;

    this.width = this.canvas.clientWidth;
    this.height = this.canvas.clientHeight;
    const scale = Math.min(window.devicePixelRatio, 2);
    this.canvas.width = Math.round(this.width * scale);
    this.canvas.height = Math.round(this.height * scale);
    if (!this.width || !this.height) return;
    this.context.setTransform(scale, 0, 0, scale, 0, 0);
    this.context.lineCap = 'round';

    this.strands = [
      ...this.edgeStrands(this.width, this.height),
      ...this.edgeStrands(this.height, this.width, true),
    ];
    this.draw();
  };

  private edgeStrands(depth: number, span: number, horizontal = false): Strand[] {
    const reach = Math.min(depth * 0.46, horizontal ? 240 : 180);
    const fade = reach / depth;
    const strokes = THREAD_COLORS.map(color => {
      const gradient = this.context.createLinearGradient(0, 0, horizontal ? 0 : depth, horizontal ? depth : 0);
      gradient.addColorStop(0, `${color}c0`);
      gradient.addColorStop(fade * 0.45, `${color}90`);
      gradient.addColorStop(fade, `${color}00`);
      gradient.addColorStop(1 - fade, `${color}00`);
      gradient.addColorStop(1 - fade * 0.45, `${color}90`);
      gradient.addColorStop(1, `${color}c0`);
      return gradient;
    });
    return createStrands(depth, span, reach, strokes, horizontal);
  }

  private readonly trackPointer = (event: PointerEvent) => {
    if (!this.motion.matches || event.pointerType !== 'mouse') return;
    const target = event.target;
    if (event.buttons || !(target instanceof Element) || this.content.contains(target) || target.closest('header')) {
      this.clearPointer();
      return;
    }

    this.pointer = { x: event.clientX, y: event.clientY };
    this.requestFrame();
  };

  private readonly leaveWindow = (event: PointerEvent) => {
    if (event.relatedTarget === null) this.clearPointer();
  };

  private readonly clearPointer = () => {
    if (!this.pointer) return;
    this.pointer = null;
    this.requestFrame();
  };

  private requestFrame() {
    if (!this.frame) this.frame = requestAnimationFrame(this.animate);
  }

  private readonly animate = (time: number) => {
    this.frame = 0;
    const elapsed = this.lastFrameTime ? time - this.lastFrameTime : 16;
    this.lastFrameTime = time;
    const blend = 1 - Math.exp(-elapsed / 70);
    let moving = false;

    for (const strand of this.strands) {
      for (const point of strand.points) {
        const dx = this.pointer ? point.x - this.pointer.x : 0;
        const dy = this.pointer ? point.y - this.pointer.y : 0;
        const distance = Math.hypot(dx, dy);
        const bend = MAX_BEND * Math.max(0, 1 - distance / HOVER_RADIUS) ** 2;
        const strength = distance > 0 ? bend / distance : 0;
        const deltaX = dx * strength - point.offsetX;
        const deltaY = dy * strength - point.offsetY;
        const unsettled = Math.abs(deltaX) > REST_THRESHOLD || Math.abs(deltaY) > REST_THRESHOLD;
        point.offsetX += deltaX * (unsettled ? blend : 1);
        point.offsetY += deltaY * (unsettled ? blend : 1);
        moving ||= unsettled;
      }
    }

    this.draw();
    if (moving) this.requestFrame();
    else this.lastFrameTime = 0;
  };

  private draw() {
    const context = this.context;
    context.clearRect(0, 0, this.width, this.height);

    for (const { points, stroke, opacity, width } of this.strands) {
      const [first, ...rest] = points;
      let previousX = first.x + first.offsetX;
      let previousY = first.y + first.offsetY;
      context.strokeStyle = stroke;
      context.globalAlpha = opacity;
      context.lineWidth = width;
      context.beginPath();
      context.moveTo(previousX, previousY);

      for (const point of rest) {
        const x = point.x + point.offsetX;
        const y = point.y + point.offsetY;
        context.quadraticCurveTo(previousX, previousY, (previousX + x) / 2, (previousY + y) / 2);
        previousX = x;
        previousY = y;
      }

      context.lineTo(previousX, previousY);
      context.stroke();
    }
  }
}

function createStrands(
  depth: number, span: number, gutter: number, strokes: CanvasGradient[], horizontal: boolean,
): Strand[] {
  // Reuse the same strand shapes when resizing the viewport.
  let seed = horizontal ? 1583 : 5279;
  const random = () => {
    seed = (Math.imul(1664525, seed) + 1013904223) >>> 0;
    return seed / 4294967296;
  };
  const count = Math.min(52, 14 + Math.round(gutter / 7));

  return [0, depth].flatMap((edge, side) => Array.from({ length: count }, (_, index) => {
    const start = (random() - 0.45) * span;
    const length = (0.58 + random() * 0.9) * span;
    const baseline = (random() * 1.02 - 0.12) * gutter;
    const sweep = gutter * (0.15 + random() * 0.47);
    const tilt = (random() - 0.5) * gutter;
    const waves = 0.6 + random() * 1.5;
    const phase = random() * Math.PI * 2;
    const samples = Math.max(16, Math.ceil(length / 16));

    const points = Array.from({ length: samples + 1 }, (_, index) => {
      const t = index / samples;
      const angle = t * waves * Math.PI * 2 + phase;
      const offset = baseline + tilt * (t - 0.5) + sweep * (Math.sin(angle) + 0.2 * Math.sin(angle * 2.3));
      const across = edge === 0 ? offset : depth - offset;
      const along = start + length * t;
      return { x: horizontal ? along : across, y: horizontal ? across : along, offsetX: 0, offsetY: 0 };
    });

    return {
      points,
      stroke: strokes[(index + side) % strokes.length],
      opacity: (0.42 + random() * 0.38) * (horizontal ? 0.55 : 1),
      width: 0.65 + random() * 0.65,
    };
  }));
}
