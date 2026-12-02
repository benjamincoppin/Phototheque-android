/* Photothèque — moteur de reconnaissance faciale (dans le navigateur)
 * Détection + empreinte (128 valeurs) + âge estimé avec face-api (modèles hébergés sur le serveur).
 * Les suggestions combinent la ressemblance, la date de la photo et la date de naissance :
 *  - impossible avant la naissance de la personne ;
 *  - comparaison prioritaire aux visages de la même période (utile pour des frères et sœurs) ;
 *  - pénalité si l'âge estimé est loin de l'âge réel à la date de la photo ;
 *  - une même personne ne peut apparaître qu'une fois par photo.
 */
(function () {
  const YEAR = 365.25 * 86400000;
  const THRESH = 0.52;   // distance maximale pour proposer une personne
  const AMBIG = 0.035;   // écart en dessous duquel on propose deux prénoms
  let faceapiReady = null;

  function scriptLoad(src) {
    return new Promise((res, rej) => {
      if (window.faceapi) return res();
      const s = document.createElement('script');
      s.src = src; s.onload = res; s.onerror = () => rej(new Error('Impossible de charger ' + src));
      document.head.appendChild(s);
    });
  }

  async function load(modelsUrl) {
    if (faceapiReady) return faceapiReady;
    faceapiReady = (async () => {
      await scriptLoad(modelsUrl.replace(/\/model\/?$/, '') + '/face-api.js');
      try { await faceapi.tf.setBackend('webgl'); } catch (e) { await faceapi.tf.setBackend('cpu'); }
      await faceapi.tf.ready();
      await Promise.all([
        faceapi.nets.ssdMobilenetv1.loadFromUri(modelsUrl),
        faceapi.nets.faceLandmark68Net.loadFromUri(modelsUrl),
        faceapi.nets.faceRecognitionNet.loadFromUri(modelsUrl),
        faceapi.nets.ageGenderNet.loadFromUri(modelsUrl),
      ]);
    })();
    return faceapiReady;
  }

  function loadImage(src) {
    return new Promise((res, rej) => {
      const img = new Image();
      img.decoding = 'async';
      img.onload = () => res(img);
      img.onerror = () => rej(new Error('image illisible'));
      img.src = src;
    });
  }

  async function detect(img) {
    const W = img.naturalWidth || img.width, H = img.naturalHeight || img.height;
    if (!W || !H) return [];
    const res = await faceapi
      .detectAllFaces(img, new faceapi.SsdMobilenetv1Options({ minConfidence: 0.55, maxResults: 40 }))
      .withFaceLandmarks().withFaceDescriptors().withAgeAndGender();
    return res
      .filter((r) => r.detection.box.width >= Math.max(36, W * 0.025))
      .map((r) => {
        const b = r.detection.box;
        return {
          x: Math.max(0, b.x / W), y: Math.max(0, b.y / H), w: Math.min(1, b.width / W), h: Math.min(1, b.height / H),
          desc: r.descriptor, age: Math.round(r.age * 10) / 10, conf: Math.round(r.detection.score * 1000) / 1000,
        };
      });
  }

  function encode(f32) {
    const bytes = new Uint8Array(f32.buffer, f32.byteOffset, f32.byteLength);
    let s = '';
    for (let i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
    return btoa(s);
  }

  function decode(b64) {
    const s = atob(b64);
    const bytes = new Uint8Array(s.length);
    for (let i = 0; i < s.length; i++) bytes[i] = s.charCodeAt(i);
    return new Float32Array(bytes.buffer);
  }

  function dist(a, b) {
    let s = 0;
    for (let i = 0; i < a.length; i++) { const d = a[i] - b[i]; s += d * d; }
    return Math.sqrt(s);
  }

  const toMs = (t) => (t ? new Date(String(t).replace(' ', 'T')).getTime() : NaN);

  // Construit le comparateur à partir des visages déjà validés
  function matcher(refs, tags) {
    const byTag = new Map();
    tags.filter((t) => t.kind === 'person').forEach((t) => byTag.set(Number(t.id), { id: Number(t.id), birth: t.birthdate ? toMs(t.birthdate) : null, refs: [] }));
    refs.forEach((r) => {
      const p = byTag.get(Number(r.tag_id));
      if (p) p.refs.push({ d: r.desc || decode(r.d), t: toMs(r.t) });
    });
    const people = [...byTag.values()].filter((p) => p.refs.length > 0);

    function candidates(face) {
      const t = face.t;
      const out = [];
      for (const p of people) {
        if (p.birth && !isNaN(t) && t < p.birth - 15 * 86400000) continue; // pas encore née/né
        const adj = [];
        for (const r of p.refs) {
          const gap = isNaN(t) || isNaN(r.t) ? 2 : Math.abs(t - r.t) / YEAR;
          adj.push(dist(face.desc, r.d) + 0.03 * Math.min(gap, 4));
        }
        adj.sort((a, b) => a - b);
        let s = adj.length > 1 ? (adj[0] + adj[1]) / 2 : adj[0];
        if (p.birth && face.age != null && !isNaN(t)) {
          const expected = (t - p.birth) / YEAR;
          if (expected < 18) s += Math.min(0.1, Math.max(0, Math.abs(face.age - expected) - 3) * 0.015);
        }
        out.push({ tag: p.id, score: s });
      }
      return out.sort((a, b) => a.score - b.score);
    }

    // Répartit les prénoms entre les visages d'une même photo (une personne = un seul visage)
    function assignPhoto(faces) {
      const lists = faces.map(candidates);
      const result = faces.map(() => ({ sug: null, score: null, alt: null }));
      const pairs = [];
      lists.forEach((l, i) => l.forEach((c) => { if (c.score < THRESH) pairs.push({ i, tag: c.tag, score: c.score }); }));
      pairs.sort((a, b) => a.score - b.score);
      const usedTag = new Set();
      pairs.forEach((pr) => {
        if (result[pr.i].sug || usedTag.has(pr.tag)) return;
        result[pr.i].sug = pr.tag;
        result[pr.i].score = Math.round(pr.score * 1000) / 1000;
        usedTag.add(pr.tag);
      });
      result.forEach((r, i) => {
        if (!r.sug) return;
        const other = lists[i].find((c) => c.tag !== r.sug);
        if (other && other.score - r.score < AMBIG && other.score < THRESH + 0.03) r.alt = other.tag;
      });
      return result;
    }

    return { candidates, assignPhoto, size: people.length };
  }

  // Regroupe les visages inconnus qui se ressemblent
  function cluster(faces, threshold) {
    const th = threshold || 0.46;
    const groups = [];
    faces.forEach((f) => {
      let best = null, bestD = th;
      for (const g of groups) {
        for (let k = 0; k < Math.min(4, g.members.length); k++) {
          const d = dist(f.desc, g.members[k].desc);
          if (d < bestD) { bestD = d; best = g; }
        }
      }
      if (best) best.members.push(f); else groups.push({ members: [f] });
    });
    return groups.sort((a, b) => b.members.length - a.members.length);
  }

  function ageLabel(birthdate, taken) {
    if (!birthdate || !taken) return '';
    const months = Math.floor((toMs(taken) - toMs(birthdate)) / (YEAR / 12));
    if (isNaN(months) || months < 0) return '';
    if (months < 24) return months + ' mois';
    return Math.floor(months / 12) + ' ans';
  }

  window.FaceCore = { load, loadImage, detect, encode, decode, matcher, cluster, ageLabel, dist, THRESH };
})();
