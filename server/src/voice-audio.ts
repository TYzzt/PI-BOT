/** Match only long, near-verbatim fragments that started during speaker playback. */
export class TranscriptEchoGuard {
  private candidate?: { id: string; reference: string; at: number };
  private lastOutput = "";
  private lastAudio = -Infinity;

  audio(now: number) { this.lastAudio = now; }
  completed(text: string) { this.lastOutput = text.slice(-2000); }
  started(id: string, partial: string, playing: boolean, now: number) {
    this.candidate = id && playing && now - this.lastAudio < 2000
      ? { id, reference: partial.trim() || this.lastOutput, at: now } : undefined;
  }
  echoed(id: string, text: string, now: number) {
    const match = this.candidate;
    if (!match || match.id !== id) return false;
    this.candidate = undefined;
    if (now - match.at > 12000) return false;
    const normalize = (s: string) => s.normalize("NFKC").toLowerCase().replace(/[^\p{L}\p{N}]/gu, "");
    const said = normalize(text);
    return said.length >= 10 && normalize(match.reference).includes(said);
  }
}

/** Stateful PCM16 mono conversion; preserves fractional position across WS chunks. */
export class PcmResampler {
  private tail = Buffer.alloc(0);
  private position = 0;
  constructor(private from: number, private to: number) {}
  convert(chunk: Buffer): Buffer {
    const input = Buffer.concat([this.tail, chunk]);
    const samples = Math.floor(input.length / 2);
    const values: number[] = [];
    while (this.position + 1 < samples) {
      const i = Math.floor(this.position), fraction = this.position - i;
      const a = input.readInt16LE(i * 2), b = input.readInt16LE((i + 1) * 2);
      values.push(Math.round(a + (b - a) * fraction));
      this.position += this.from / this.to;
    }
    const consumed = Math.min(Math.floor(this.position), samples);
    this.tail = Buffer.from(input.subarray(consumed * 2));
    this.position -= consumed;
    const output = Buffer.alloc(values.length * 2);
    values.forEach((sample, i) => output.writeInt16LE(sample, i * 2));
    return output;
  }
}
