// projectM for the web player's visualizer (static/viz.js). MilkDrop presets, on WebGL 2: no https needed.
import make from './projectm_web.js';

export const supported = () => { try { return !!document.createElement('canvas').getContext('webgl2'); } catch { return false; } };

export class ProjectM {
  #m; #canvas; #size = ''; #pcm = 0; #room = 0;
  /** One for each page; the canvas has an id and is in the document. */
  static async create(canvas) {
    const p = new ProjectM(), m = p.#m = await make(); p.#canvas = canvas;
    const at = m.stringToNewUTF8('#' + canvas.id), ok = m._viz_start(at, canvas.width, canvas.height); m._free(at);
    if (!ok) throw new Error('no WebGL 2 here');
    return p;
  }
  /** The text of a .milk file. */
  show(text) {
    const at = this.#m.stringToNewUTF8(text), why = this.#m._viz_load(at); this.#m._free(at);
    if (why) throw new Error('preset refused: ' + this.#m.UTF8ToString(why));
  }
  /** Interleaved stereo Float32Array. */
  push(pcm) {
    if (pcm.length > this.#room) { this.#m._free(this.#pcm); this.#pcm = this.#m._malloc(pcm.length * 4); this.#room = pcm.length; }
    this.#m.HEAPF32.set(pcm, this.#pcm >> 2); this.#m._viz_push(this.#pcm, pcm.length >> 1);
  }
  draw() {
    const { width, height } = this.#canvas, size = width + 'x' + height;
    if (size !== this.#size) { this.#size = size; this.#m._viz_size(width, height); }
    this.#m._viz_draw();
  }
}
