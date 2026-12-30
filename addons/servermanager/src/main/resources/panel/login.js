(() => {
  const link = location.hash.slice(1);
  history.replaceState(null, '', '/');
  if (!link) return;
  const state = document.getElementById('state');
  state.textContent = 'Opening your session…';
  fetch('/api/login', {
    method: 'POST', credentials: 'same-origin', mode: 'same-origin',
    referrerPolicy: 'strict-origin', redirect: 'error',
    headers: { 'Content-Type': 'application/json', 'X-ServerManager': '1' },
    body: JSON.stringify({ link })
  }).then(response => response.json()).then(data => {
    if (data.path) location.replace(data.path);
    else state.textContent = (data.error || 'Link expired.') + ' Request a new link in Minecraft.';
  }).catch(() => { state.textContent = 'Could not reach the server. Request a new link in Minecraft.'; });
})();
