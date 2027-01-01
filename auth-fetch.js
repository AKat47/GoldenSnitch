// auth-fetch.js — attach the session token to every same-origin /api/ call.
//
// /api/login returns a signed token that the pages keep in localStorage
// ('gc_auth'). The API functions verify it server-side (api/_auth.js), so
// this wrapper adds `Authorization: Bearer <token>` to fetch('/api/...')
// calls and sends the user back to the login page when the server answers
// 401 (missing, invalid or expired session). Loaded right after the inline
// auth guard on every signed-in page.
(function () {
  if (typeof window === 'undefined' || typeof window.fetch !== 'function') return;
  var nativeFetch = window.fetch;

  function isApiUrl(u) {
    if (typeof u !== 'string') return false;
    if (u.indexOf('/api/') === 0) return true;
    var origin = window.location && window.location.origin;
    return !!origin && u.indexOf(origin + '/api/') === 0;
  }

  function signOut() {
    try {
      localStorage.removeItem('gc_auth');
      localStorage.removeItem('gc_auth_exp');
      localStorage.removeItem('gc_auth_user');
    } catch (e) {}
    window.location.replace('/login.html');
  }

  window.fetch = function (input, init) {
    if (!isApiUrl(input)) return nativeFetch.apply(window, arguments);
    var token = null;
    try { token = localStorage.getItem('gc_auth'); } catch (e) {}
    var opts = Object.assign({}, init || {});
    var headers = new Headers(opts.headers || {});
    if (token) headers.set('Authorization', 'Bearer ' + token);
    opts.headers = headers;
    return nativeFetch.call(window, input, opts).then(function (resp) {
      if (resp && resp.status === 401) signOut();
      return resp;
    });
  };
})();
