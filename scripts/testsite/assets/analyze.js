/* Photothèque — pont d'analyse pour l'appli Android.
 * L'appli charge cette page dans une vue cachée, puis appelle ptAnalyze(clé, adresse de l'image, date en ms).
 * Les résultats repartent vers l'appli par l'objet AndroidTri (ready / result).
 */
(function () {
  const bridge = window.AndroidTri || { ready: (j) => console.log('ready', j), result: (k, j) => console.log('result', k, j) };
  let ok = false;

  (async () => {
    try {
      const refs = await api('faces/refs');
      await TriageCore.init(TRI.models, refs);
      ok = true;
      let gpu = '';
      try { gpu = faceapi.tf.getBackend() + (faceapi.tf.getBackend() === 'webgl' ? ' f32=' + faceapi.tf.env().getBool('WEBGL_RENDER_FLOAT32_ENABLED') : ''); } catch (e) { gpu = '?'; }
      bridge.ready(JSON.stringify({ ok: true, people: TriageCore.knownPeople(), backend: gpu,
        tags: (refs.tags || []).map((t) => ({ id: Number(t.id), name: t.name, kind: t.kind, color: t.color })) }));
    } catch (e) {
      bridge.ready(JSON.stringify({ ok: false, error: e.message || String(e) }));
    }
  })();

  function loadImage(src) {
    return new Promise((res, rej) => {
      const img = new Image();
      img.onload = () => res(img);
      img.onerror = () => rej(new Error('image illisible'));
      img.src = src;
    });
  }

  window.ptAnalyze = async function (key, src, takenMs) {
    try {
      if (!ok) throw new Error('analyse indisponible');
      const img = await loadImage(src);
      const r = await TriageCore.analyze(img, img.naturalWidth, img.naturalHeight, takenMs || null);
      bridge.result(key, JSON.stringify({ ok: true, people: r.people, faces: r.faces, w: img.naturalWidth, h: img.naturalHeight, raw: r.raw }));
    } catch (e) {
      bridge.result(key, JSON.stringify({ ok: false, error: e.message || String(e) }));
    }
  };
})();
