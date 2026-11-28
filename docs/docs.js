// Builds the header and the side list that every documentation page shares.
(function () {
    var pages = [
        ['Start here', [
            ['index.html', 'Overview'],
            ['getting-started.html', 'Getting started'],
            ['configuration.html', 'Configuration reference'],
            ['architecture.html', 'How it fits together']
        ]],
        ['Servers', [
            ['http.html', 'Web server (HTTP)'],
            ['websocket.html', 'WebSocket server'],
            ['tcp.html', 'TCP, bridge and proxy']
        ]],
        ['Data', [
            ['database.html', 'Database and queries'],
            ['accounts.html', 'Accounts and sessions'],
            ['crud.html', 'CRUD objects']
        ]],
        ['Running it', [
            ['console.html', 'Console and caretaker'],
            ['deployment.html', 'Deployment'],
            ['upgrading.html', 'Changes in 2.0']
        ]]
    ];
    var here = location.pathname.split('/').pop() || 'index.html';
    var tabs = [['index.html', 'Overview'], ['getting-started.html', 'Guide'], ['configuration.html', 'Configuration'], ['api/index.html', 'API'], ['../demo/', 'Live demo']];

    var top = document.createElement('div');
    top.id = 'top';
    var html = '<a class="brand" href="index.html">JBend 2.0</a><nav aria-label="Sections">';
    tabs.forEach(function (t) { html += '<a href="' + t[0] + '"' + (t[0] === here ? ' class="here" aria-current="page"' : '') + '>' + t[1] + '</a>'; });
    html += '</nav><button id="menuBtn" type="button" aria-expanded="false">All pages</button>';
    top.innerHTML = html;

    var sub = document.createElement('div');
    sub.id = 'sub';
    sub.innerHTML = '<a href="https://github.com/kanetempleton/JBend">Source on GitHub</a> | <a href="/jbend">Project page</a> | <a href="/">kanetempleton.com</a>';

    var side = document.createElement('div');
    side.id = 'side';
    var s = '';
    pages.forEach(function (group) {
        s += '<h2>' + group[0] + '</h2><ul>';
        group[1].forEach(function (p) { s += '<li><a href="' + p[0] + '"' + (p[0] === here ? ' class="here" aria-current="page"' : '') + '>' + p[1] + '</a></li>'; });
        s += '</ul>';
    });
    s += '<h2>API packages</h2><ul>';
    ['com', 'com.server', 'com.server.protocol', 'com.server.web', 'com.server.entity', 'com.server.login', 'com.db', 'com.db.crud', 'com.console', 'com.lang.conf', 'com.util'].forEach(function (p) {
        s += '<li><a href="api/' + p.replace(/\./g, '/') + '/package-summary.html">' + p + '</a></li>';
    });
    side.innerHTML = s + '</ul>';

    var main = document.querySelector('main');
    var frame = document.createElement('div');
    frame.id = 'frame';
    main.parentNode.insertBefore(top, main);
    main.parentNode.insertBefore(sub, main);
    main.parentNode.insertBefore(frame, main);
    frame.appendChild(side);
    frame.appendChild(main);

    var f = document.createElement('footer');
    f.innerHTML = 'JBend 2.0 documentation. Written by Kane Templeton. The API pages are generated from the source with javadoc.';
    main.appendChild(f);

    document.getElementById('menuBtn').addEventListener('click', function () {
        var open = side.classList.toggle('open');
        this.setAttribute('aria-expanded', open ? 'true' : 'false');
    });
})();
