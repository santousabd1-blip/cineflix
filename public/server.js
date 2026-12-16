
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
const VIDEOS = path.join(UPLOADS, 'videos');
const POSTERS = path.join(UPLOADS, 'posters');

const DB_FILE = path.join(DATA, 'site.json');
const ADMIN_FILE = path.join(DATA, 'admin.json');

const ADMIN_USERNAME = 'Shanto';

// Create required folders
for (const dir of [DATA, VIDEOS, POSTERS]) {
  fs.mkdirSync(dir, { recursive: true });
}

// Create database if missing
if (!fs.existsSync(DB_FILE)) {
  fs.writeFileSync(DB_FILE, JSON.stringify({ movies: [] }, null, 2));
}

// JSON helpers
function readJson(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch {
    return fallback;
  }
}

function writeJson(file, value) {
  const tempFile = file + '.tmp';
  fs.writeFileSync(tempFile, JSON.stringify(value, null, 2));
  fs.renameSync(tempFile, file);
}

function safeName(name) {
  return String(name || 'file')
    .replace(/[^a-zA-Z0-9._-]/g, '_')
    .slice(0, 100);
}

// Admin authentication middleware
function requireAdmin(req, res, next) {
  if (req.session && req.session.admin === true) {
    return next();
  }

  return res.status(401).json({
    error: 'Please log in as admin.'
  });
}

// Start an admin session and save it before responding
function createAdminSession(req, res) {
  req.session.regenerate((err) => {
    if (err) {
      return res.status(500).json({
        error: 'Could not start admin session.'
      });
    }

    req.session.admin = true;

    req.session.save((saveError) => {
      if (saveError) {
        return res.status(500).json({
          error: 'Could not save admin session.'
        });
      }

      res.json({ ok: true });
    });
  });
}

// Trust Render's HTTPS proxy
app.set('trust proxy', 1);

app.disable('x-powered-by');

app.use(helmet({
  contentSecurityPolicy: false
}));

app.use(express.json({
  limit: '1mb'
}));

// Session configuration
app.use(session({
  name: 'cineflix.sid',

  secret: process.env.SESSION_SECRET ||
    'cineflix-change-this-secret-before-production-2026',

  resave: false,
  saveUninitialized: false,

  cookie: {
    httpOnly: true,
    secure: 'auto',
    sameSite: 'lax',
    maxAge: 8 * 60 * 60 * 1000
  }
}));

// Static files
app.use('/uploads', express.static(UPLOADS, {
  fallthrough: false,
  maxAge: '1h'
}));

app.use(express.static(path.join(ROOT, 'public')));

// Login rate limit
const loginLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  limit: 10,
  standardHeaders: true,
  legacyHeaders: false
});

// Check server
app.get('/api/health', (req, res) => {
  res.json({
    ok: true,
    message: 'CineFlix server is running.'
  });
});

// Check admin status
app.get('/api/status', (req, res) => {
  res.json({
    setupComplete: fs.existsSync(ADMIN_FILE),
    loggedIn: !!(req.session && req.session.admin === true),
    username: ADMIN_USERNAME
  });
});

// First-time admin setup
app.post('/api/setup', loginLimiter, async (req, res) => {
  if (fs.existsSync(ADMIN_FILE)) {
    return res.status(403).json({
      error: 'Admin account already exists. Setup is closed.'
    });
  }

  const password = String(
    (req.body && req.body.password) || ''
  );

  if (password.length < 12) {
    return res.status(400).json({
      error: 'Password must be at least 12 characters.'
    });
  }

  try {
    const passwordHash = await bcrypt.hash(password, 12);

    writeJson(ADMIN_FILE, {
      username: ADMIN_USERNAME,
      passwordHash,
      createdAt: new Date().toISOString()
    });

    createAdminSession(req, res);
  } catch (err) {
    console.error('Setup error:', err);

    res.status(500).json({
      error: 'Could not create admin account.'
    });
  }
});

// Admin login
app.post('/api/login', loginLimiter, async (req, res) => {
  try {
    const admin = readJson(ADMIN_FILE, null);

    if (!admin) {
      return res.status(400).json({
        error: 'Create the admin password first.'
      });
    }

    const username = String(
      (req.body && req.body.username) || ''
    ).trim();

    const password = String(
      (req.body && req.body.password) || ''
    );

    const valid =
      username === admin.username &&
      await bcrypt.compare(password, admin.passwordHash);

    if (!valid) {
      return res.status(401).json({
        error: 'Incorrect username or password.'
      });
    }

    createAdminSession(req, res);

  } catch (err) {
    console.error('Login error:', err);

    res.status(500).json({
      error: 'Login failed. Please try again.'
    });
  }
});

// Admin logout
app.post('/api/logout', requireAdmin, (req, res) => {
  req.session.destroy((err) => {
    if (err) {
      return res.status(500).json({
        error: 'Could not log out.'
      });
    }

    res.clearCookie('cineflix.sid', {
      httpOnly: true,
      secure: 'auto',
      sameSite: 'lax
    });

    res.json({ ok: true });
  });
});

// Public movie list
app.get('/api/movies', (req, res) => {
  const db = readJson(DB_FILE, { movies: [] });
  res.json(db.movies || []);
});

// Movie upload storage
const storage = multer.diskStorage({
  destination: (req, file, cb) => {
    if (file.fieldname === 'poster') {
      cb(null, POSTERS);
    } else {
      cb(null, VIDEOS);
    }
  },

  filename: (req, file, cb) => {
    const ext = path.extname(
      safeName(file.originalname)
    ).toLowerCase();

    const filename =
      Date.now() + '-' +
      Math.random().toString(36).slice(2, 9) +
      ext;

    cb(null, filename);
  }
});

const upload = multer({
  storage,

  limits: {
    fileSize: 2 * 1024 * 1024 * 1024,
    files: 2
  },

  fileFilter: (req, file, cb) => {
    const validVideo =
      file.fieldname === 'video' &&
      /^video\/(mp4|webm|quicktime)$/.test(file.mimetype);

    const validPoster =
      file.fieldname === 'poster' &&
      /^image\/(jpeg|png|webp)$/.test(file.mimetype);

    if (validVideo || validPoster) {
      return cb(null, true);
    }

    cb(new Error(
      'Use MP4/WebM video and JPG/PNG/WebP poster files.'
    ));
  }
});

// Upload movie (admin only)
app.post(
  '/api/movies',
  requireAdmin,
  upload.fields([
    { name: 'video', maxCount: 1 },
    { name: 'poster', maxCount: 1 }
  ]),
  (req, res) => {
    const title = String(req.body.title || '')
      .trim()
      .slice(0, 100);

    const description = String(req.body.description || '')
      .trim()
      .slice(0, 1000);

    const genre = String(req.body.genre || 'Other')
      .trim()
      .slice(0, 40);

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

      posterUrl: req.files.poster && req.files.poster[0]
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

// Delete movie (admin only)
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
    if (!url || !url.startsWith('/uploads/')) continue;

    const file = path.resolve(
      ROOT,
      '.' + url
    );

    if (
      (file.startsWith(VIDEOS + path.sep) ||
       file.startsWith(POSTERS + path.sep)) &&
      fs.existsSync(file)
    ) {
      fs.unlinkSync(file);
    }
  }

  db.movies = db.movies.filter(
    m => m.id !== req.params.id
  );

  writeJson(DB_FILE, db);

  res.json({ ok: true });
});

// Error handler
app.use((err, req, res, next) => {
  console.error('Server error:', err);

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

// Start server
app.listen(PORT, () => {
  console.log('CineFlix running on port ' + PORT);
});
