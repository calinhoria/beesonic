document.querySelector('#url').value = new URLSearchParams(location.search).get('server') || '';
document.querySelector('form').onsubmit = (e) => {
  e.preventDefault();
  const said = document.querySelector('p');
  said.textContent = '';
  window.__TAURI_INTERNALS__.invoke('open_server', { url: document.querySelector('#url').value }).catch((x) => { said.textContent = String(x); });
};
