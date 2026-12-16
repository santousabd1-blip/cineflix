
const express = require('express');
const session = require('express-session');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const multer = require('multer');
const bcrypt = require('bcryptjs');
const fs = require('fs');
const path = require('path');

const app = express();

app.set('trust proxy', 1);

const PORT = process.env.PORT || 3000;
const ROOT = __dirname;
const DATA = path.join(ROOT, 'data');
const UPLOADS = path.join(ROOT, 'uploads');
const DB_FILE = path.join(DATA, 'site.json');
const ADMIN_FILE = path.join(DATA, 'admin.json');

for (const dir of [
  DATA,
  path.join(UPLOADS, 'videos'),
  path.join(UPLOADS, 'posters')
]) {
  fs.mkdirSync(dir, { recursive: true });
}

if (!fs.existsSync(DB_FILE)) {
  fs.writeFileSync(DB_FILE, JSON.stringify({ movies: [] }, null, 2));
}

function readJson(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch {
    return fallback;
  }
}

function writeJson(file, value) {
  const tmp = file + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(value, null, 2));
  fs.renameSync(tmp, file);
}

function safeName(name) {
  return String(name || 'file')
    .replace(/[^a-zA-Z0-9._-]/g, '_')
    .slice(0, 100);
}

function requireAdmin(req, res, next) {
  if (req.session && req.session.admin === true) {
    return next();
  }
  return res.status(401).json({
    error: 'Please log in as admin.'
  });
}

app.disable('x-powered-by');

app.use(helmet({
  contentSecurityPolicy: false
}));

app.use(express.json({
  limit: '1mb'
}));

app.use(session({
  name: 'cineflix.sid',
  secret: process.env.SESSION_SECRET ||
    'CHANGE-ME-before-deploying-cineflix-session-secret',
  resave: false,
  saveUninitialized: false,
  cookie: {
    httpOnly: true,
    sameSite: 'lax',
    secure: 'auto',
    maxAge: 8 * 60 * 60 * 1000
  }
}));

app.use('/uploads', express.static(UPLOADS, {
  fallthrough: false,
  maxAge: '1h'
}));

app.use(express.static(path.join(ROOT, 'public')));

const loginLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  limit: 10,
  standardHeaders: true,
  legacyHeaders: false
});

app.get('/api/status', (req, res) => {
  res.set('Cache-Control', 'no-store');

  res.json({
    setupComplete: fs.existsSync(ADMIN_FILE),
    loggedIn: !!(req.session && req.session.admin),
    username: 'Shanto'
  });
});

app.post('/api/setup', loginLimiter, async (req, res) => {
  if (fs.existsSync(ADMIN_FILE)) {
    return res.status(403).json({
      error: 'Admin account already exists. Setup is closed.'
    });
  }

  const password = String(req.body.password || '');

  if (password.length < 12) {
    return res.status(400).json({
      error: 'Choose a password with at least 12 characters.'
    });
  }

  try {
    const hash = await bcrypt.hash(password, 12);

    writeJson(ADMIN_FILE, {
      username: 'Shanto',
      passwordHash: hash,
      createdAt: new Date().toISOString()
    });

    req.session.regenerate(err => {
      if (err) {
        return res.status(500).json({
          error: 'Could not start session.'
        });
      }

      req.session.admin = true;

      req.session.save(err => {
        if (err) {
          return res.status(500).json({
            error: 'Session could not be saved.'
          });
        }

        res.json({
          ok: true,
          message: 'Admin account created.'
        });
      });
    });
  } catch (err) {
    res.status(500).json({
      error: 'Setup failed.'
    });
  }
});

app.post('/api/login', loginLimiter, async (req, res) => {
  try {
    const admin = readJson(ADMIN_FILE, null);

    if (!admin) {
      return res.status(400).json({
        error: 'Create the admin password first.'
      });
    }

    const username = String(req.body.username || '');
    const password = String(req.body.password || '');

    const valid =
      username === admin.username &&
      await bcrypt.compare(password, admin.passwordHash);

    if (!valid) {
      return res.status(401).json({
        error: 'Incorrect username or password.'
      });
    }

    req.session.regenerate(err => {
      if (err) {
        return res.status(500).json({
          error: 'Could not start session.'
        });
      }

      req.session.admin = true;

      req.session.save(err => {
        if (err) {
          return res.status(500).json({
            error: 'Session could not be saved.'
          });
        }

        res.json({
          ok: true,
          message: 'Logged in.'
        });
      });
    });
  } catch (err) {
    res.status(500).json({
      error: 'Login failed.'
    });
  }
});

app.post('/api/logout', requireAdmin, (req, res) => {
  req.session.destroy(err => {
    if (err) {
      return res.status(500).json({
        error: 'Logout failed.'
      });
    }

    res.clearCookie('cineflix.sid', {
      httpOnly: true,
      sameSite: 'lax',
      secure: 'auto'
    });

    res.json({ ok: true });
  });
});

app.get('/api/movies', (req, res) => {
  const db = readJson(DB_FILE, { movies: [] });
  res.json(db.movies || []);
});

const storage = multer.diskStorage({
  destination: (req, file, cb) => {
    cb(
      null,
      file.fieldname === 'poster'
        ? path.join(UPLOADS, 'posters')
        : path.join(UPLOADS, 'videos')
    );
  },

  filename: (req, file, cb) => {
    cb(
      null,
      Date.now() + '-' +
      Math.random().toString(36).slice(2, 9) +
      path.extname(safeName(file.originalname)).toLowerCase()
    );
  }
});

const upload = multer({
  storage,
  limits: {
    fileSize: 2 * 1024 * 1024 * 1024,
    files: 2
  },

  fileFilter: (req, file, cb) => {
    const ok = file.fieldname === 'poster'
      ? /^image\/(jpeg|png|webp)$/.test(file.mimetype)
      : /^video\/(mp4|webm|quicktime)$/.test(file.mimetype);

    cb(
      ok ? null : new Error(
        'Use MP4/WebM video and JPG/PNG/WebP poster files.'
      ),
      ok
    );
  }
});

app.post(
  '/api/movies',
  requireAdmin,
  upload.fields([
    { name: 'video', maxCount: 1 },
    { name: 'poster', maxCount: 1 }
  ]),
  (req, res) => {
    const title = String(req.body.title || '').trim().slice(0, 100);
    const description = String(req.body.description || '').trim().slice(0, 1000);
    const genre = String(req.body.genre || 'Other').trim().slice(0, 40);

    if (!title || !req.files || !req.files.video || !req.files.video[0]) {
      return res.status(400).json({
        error: 'Movie title and video file are required.'
      });
    }

    const db = readJson(DB_FILE, { movies: [] });

    const movie = {
      id: Date.now().toString(36) +
        Math.random().toString(36).slice(2, 7),
      title,
      description,
      genre,
      videoUrl: '/uploads/videos/' +
        path.basename(req.files.video[0].filename),
      posterUrl:
        req.files.poster && req.files.poster[0]
          ? '/uploads/posters/' +
            path.basename(req.files.poster[0].filename)
          : '',
      createdAt: new Date().toISOString()
    };

    db.movies.unshift(movie);
    writeJson(DB_FILE, db);

    res.json({
      ok: true,
      movie
    });
  }
);

app.delete('/api/movies/:id', requireAdmin, (req, res) => {
  const db = readJson(DB_FILE, { movies: [] });

  const movie = (db.movies || []).find(
    m => m.id === req.params.id
  );

  if (!movie) {
    return res.status(404).json({
      error: 'Movie not found.'
    });
  }

  for (const url of [movie.videoUrl, movie.posterUrl]) {
    if (url && url.startsWith('/uploads/')) {
      const file = path.join(ROOT, url.replace(/^\//, ''));

      if (file.startsWith(UPLOADS) && fs.existsSync(file)) {
        fs.unlinkSync(file);
      }
    }
  }

  db.movies = db.movies.filter(
    m => m.id !== req.params.id
  );

  writeJson(DB_FILE, db);

  res.json({ ok: true });
});

app.use((err, req, res, next) => {
  if (err instanceof multer.MulterError) {
    return res.status(400).json({
      error: err.message
    });
  }

  if (err) {
    return res.status(400).json({
      error: err.message || 'Request failed.'
    });
  }

  next();
});

app.listen(PORT, () => {
  console.log(`CineFlix running on port ${PORT}`);
});
