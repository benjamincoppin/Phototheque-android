/* Photothèque — fonctions communes */
(function () {
  const meta = (n) => (document.querySelector('meta[name="' + n + '"]') || {}).content || '';
  const BASE = meta('base');
  const CSRF = meta('csrf');

  window.U = (path) => BASE + '/' + String(path).replace(/^\//, '');

  window.api = async function (path, data, method) {
    const opts = {
      method: method || (data === undefined ? 'GET' : 'POST'),
      headers: { 'X-Requested-With': 'fetch', 'X-CSRF': CSRF },
      credentials: 'same-origin',
    };
    if (data instanceof FormData) opts.body = data;
    else if (data !== undefined) { opts.body = JSON.stringify(data); opts.headers['Content-Type'] = 'application/json'; }
    const res = await fetch(U('ajax/' + path.replace(/^\//, '')), opts);
    let json = {};
    try { json = await res.json(); } catch (e) { json = { error: 'Réponse invalide du serveur (' + res.status + ').' }; }
    if (!res.ok || json.error) {
      if (res.status === 401) location.href = U('login');
      throw new Error(json.error || ('Erreur ' + res.status));
    }
    return json;
  };

  let toastTimer;
  window.toast = function (msg, isError) {
    const t = document.getElementById('toast');
    if (!t) return alert(msg);
    t.textContent = msg;
    t.classList.toggle('error', !!isError);
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), 3200);
  };

  window.newFolder = async function () {
    const name = prompt('Nom du nouveau dossier :');
    if (!name || !name.trim()) return null;
    const r = await api('folder/create', { name: name.trim() });
    toast('Dossier « ' + r.name + ' » créé.');
    return r;
  };

  window.newTag = async function () {
    const name = prompt('Nom du nouveau tag (prénom, lieu, événement…) :');
    if (!name || !name.trim()) return null;
    const kind = confirm('Est-ce une personne ?\nOK = personne · Annuler = autre (lieu, événement…)') ? 'person' : 'other';
    const r = await api('tag/create', { name: name.trim(), kind });
    toast('Tag « ' + r.name + ' » créé.');
    return r;
  };

  window.esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  if ('serviceWorker' in navigator) {
    window.addEventListener('load', () => navigator.serviceWorker.register(U('sw.js')).catch(() => {}));
  }

  document.addEventListener('click', async (ev) => {
    const b = ev.target.closest('[data-new-folder]');
    if (b) {
      try { if (await newFolder()) location.reload(); } catch (e) { toast(e.message, true); }
    }
    const t = ev.target.closest('[data-toggle-sidebar]');
    if (t) document.getElementById('sidebar')?.classList.toggle('open');
  });
})();
