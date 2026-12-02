/* Photothèque — analyse avant envoi : y a-t-il des personnes, et lesquelles ?
 * Utilisé par la page Envoyer du site et par l'écran de tri de l'appli Android (via une page cachée).
 * S'appuie sur FaceCore (face-api, modèles hébergés sur le serveur) et sur les visages déjà validés.
 */
(function () {
  const SURE = 0.45; // en dessous : suggestion sûre (pré-cochée), au-dessus : « ? »
  const MAX_SIDE = 1280; // taille de travail pour la détection
  let matcher = null;
  let tagsById = new Map();

  let tinyReady = false;

  async function init(modelsUrl, refsData) {
    await FaceCore.load(modelsUrl);
    try { await faceapi.nets.tinyFaceDetector.loadFromUri(modelsUrl); tinyReady = true; } catch (e) { tinyReady = false; }
    setRefs(refsData);
  }

  // Double vérification : le premier détecteur confond parfois un animal ou un motif avec un visage.
  // Un visage est gardé si le second détecteur le trouve aussi au même endroit, ou si le premier est quasi certain.
  async function confirmFaces(canvas, raw) {
    if (!tinyReady || !raw.length) return raw;
    const W = canvas.width, H = canvas.height;
    const tiny = (await faceapi.detectAllFaces(canvas, new faceapi.TinyFaceDetectorOptions({ inputSize: 608, scoreThreshold: 0.4 })))
      .map((d) => ({ x: d.box.x / W, y: d.box.y / H, w: d.box.width / W, h: d.box.height / H }));
    const iou = (a, b) => {
      const ix = Math.max(0, Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x));
      const iy = Math.max(0, Math.min(a.y + a.h, b.y + b.h) - Math.max(a.y, b.y));
      const inter = ix * iy;
      return inter / (a.w * a.h + b.w * b.h - inter || 1);
    };
    return raw.filter((f) => (f.conf || 0) >= 0.95 || tiny.some((t) => iou(f, t) > 0.25));
  }

  function setRefs(refsData) {
    const tags = (refsData && refsData.tags) || [];
    tagsById = new Map(tags.map((t) => [Number(t.id), t]));
    matcher = FaceCore.matcher((refsData && refsData.refs) || [], tags);
  }

  /** Réduit une image (bitmap, img, vidéo) sur un canvas de travail. */
  function toCanvas(src, w, h, max) {
    const r = Math.min(1, max / Math.max(w, h));
    const c = document.createElement('canvas');
    c.width = Math.max(1, Math.round(w * r));
    c.height = Math.max(1, Math.round(h * r));
    c.getContext('2d').drawImage(src, 0, 0, c.width, c.height);
    return c;
  }

  /**
   * Analyse une image déjà décodée. takenMs : date de la photo (sert à départager selon l'âge).
   * Retourne les visages avec, pour chacun, la personne suggérée (sug), une alternative (alt),
   * le score et si la suggestion est sûre.
   */
  async function analyze(src, w, h, takenMs) {
    const canvas = toCanvas(src, w, h, MAX_SIDE);
    const all = await FaceCore.detect(canvas);
    const raw = await confirmFaces(canvas, all);
    raw.forEach((f) => (f.t = takenMs || NaN));
    const assigned = matcher && matcher.size ? matcher.assignPhoto(raw) : raw.map(() => ({ sug: null, alt: null, score: null }));
    const faces = raw.map((f, i) => {
      const a = assigned[i];
      const sure = !!(a.sug && a.score != null && a.score < SURE && !a.alt);
      return {
        x: round(f.x), y: round(f.y), w: round(f.w), h: round(f.h), d: FaceCore.encode(f.desc), age: f.age,
        sug: a.sug || null, alt: a.alt || null, score: a.score, sure,
      };
    });
    // raw : scores bruts de détection (diagnostic)
    return { faces, people: faces.length > 0, raw: all.map((f) => f.conf) };
  }

  const round = (v) => Math.round(v * 10000) / 10000;

  /** Date de prise de vue lue dans l'EXIF d'un JPEG (DateTimeOriginal), en millisecondes ou null. */
  async function exifDate(file) {
    try {
      if (!/jpe?g$/i.test(file.type) && !/\.jpe?g$/i.test(file.name)) return null;
      const buf = new DataView(await file.slice(0, 262144).arrayBuffer());
      if (buf.getUint16(0) !== 0xffd8) return null;
      let off = 2;
      while (off + 4 < buf.byteLength) {
        const marker = buf.getUint16(off);
        const len = buf.getUint16(off + 2);
        if (marker === 0xffe1 && buf.getUint32(off + 4) === 0x45786966) return readTiffDate(buf, off + 10);
        if ((marker & 0xff00) !== 0xff00) return null;
        off += 2 + len;
      }
    } catch (e) { /* fichier illisible : pas de date */ }
    return null;
  }

  function readTiffDate(v, tiff) {
    const le = v.getUint16(tiff) === 0x4949;
    const u16 = (o) => v.getUint16(tiff + o, le);
    const u32 = (o) => v.getUint32(tiff + o, le);
    const findTag = (ifd, tag) => {
      const n = u16(ifd);
      for (let i = 0; i < n; i++) {
        const e = ifd + 2 + i * 12;
        if (u16(e) === tag) return e;
      }
      return -1;
    };
    const ifd0 = u32(4);
    const exifPtr = findTag(ifd0, 0x8769);
    const tryTag = (ifd, tag) => {
      const e = findTag(ifd, tag);
      if (e < 0) return null;
      const o = u32(e + 8);
      let s = '';
      for (let i = 0; i < 19; i++) s += String.fromCharCode(v.getUint8(tiff + o + i));
      const m = s.match(/^(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})/);
      if (!m || m[1] === '0000') return null;
      return new Date(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]).getTime();
    };
    if (exifPtr >= 0) {
      const t = tryTag(u32(exifPtr + 8), 0x9003);
      if (t) return t;
    }
    return tryTag(ifd0, 0x0132);
  }

  const tagName = (id) => (tagsById.get(Number(id)) || {}).name || '?';
  const tagColor = (id) => (tagsById.get(Number(id)) || {}).color || '#5B616E';
  const knownPeople = () => (matcher ? matcher.size : 0);

  window.TriageCore = { init, setRefs, analyze, exifDate, toCanvas, tagName, tagColor, knownPeople, SURE };
})();
