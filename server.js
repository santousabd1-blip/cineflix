
const express = require('express');
const session = require('express-session');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const multer = require('multer');
const bcrypt = require('bcryptjs');
const crypto = require('crypto');
const path = require('path');
const {
  S3Client,
  GetObjectCommand,
  PutObjectCommand,
  DeleteObjectCommand
} = require('@aws-sdk/client-s3');

const app = express();

app.set('trust proxy', 1);

const PORT = process.env.PORT || 3000;
const ROOT = __dirname;
const BUCKET = process.env.S3_BUCKET || 'cineflix-media';

if (!process.env.SESSION_SECRET) {
  console.error('SESSION_SECRET environment variable is missing.');
  process.exit(1);
}

if (
  !process.env.AWS_ACCESS_KEY_ID ||
  !process.env.AWS_SECRET_ACCESS_KEY ||
  !process.env.AWS_ENDPOINT_URL_S3
) {
  console.error('Tigris Storage environment variables are missing.');
  process.exit(1);
}

const s3 = new S3Client({
  region: process.env.AWS_REGION || 'auto',
  endpoint: process.env.AWS_ENDPOINT_URL_S3,
  credentials: {
    accessKeyId: process.env.AWS_ACCESS_KEY_ID,
    secretAccessKey: process.env.AWS_SECRET_ACCESS_KEY
  }
});

const KEYS = {
  site: 'cineflix/site.json',
  admin: 'cineflix/admin.json',
  categories: 'cineflix/categories.json',
  visitors: 'cineflix/visitors.json',
  settings: 'cineflix/settings.json'
};

const DEFAULT_SETTINGS = {
  requireVisitorLogin: true
};

app.use(helmet({
  crossOriginResourcePolicy: { policy: 'cross-origin' },
  contentSecurityPolicy: false
}));

app.use(express.json({ limit: '2mb' }));
app.use(express.urlencoded({ extended: true }));

app.use(session({
  name: 'cineflix.sid',
  secret: process.env.SESSION_SECRET,
  resave: false,
  saveUninitialized: false,
  cookie: {
    httpOnly: true,
    secure: 'auto',
    sameSite: 'lax',
    maxAge: 7 * 24 * 60 * 60 * 1000
  }
}));

app.use(express.static(path.join(ROOT, 'public')));

const loginLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  limit: 20,
  standardHeaders: 'draft-7',
  legacyHeaders: false
});

const upload = multer({
  storage: multer.memoryStorage(),
  limits: {
    fileSize: 2 * 1024 * 1024 * 1024
  }
});

function makeId() {
  return crypto.randomUUID();
}

function sendError(res, error, message = 'Server error') {
  console.error(error);
  if (!res.headersSent) {
    res.status(500).json({ error: message });
  }
}

async function readJSON(key, fallback) {
  try {
    const result = await s3.send(new GetObjectCommand({
      Bucket: BUCKET,
      Key: key
    }));

    const chunks = [];
    for await (const chunk of result.Body) {
      chunks.push(chunk);
    }

    return JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch (error) {
    if (
      error.name === 'NoSuchKey' ||
      error.name === 'NotFound' ||
      error.$metadata?.httpStatusCode === 404
    ) {
      return fallback;
    }
    throw error;
  }
}

async function writeJSON(key, data) {
  await s3.send(new PutObjectCommand({
    Bucket: BUCKET,
    Key: key,
    Body: JSON.stringify(data, null, 2),
    ContentType: 'application/json'
  }));
}

async function getMovies() {
  const data = await readJSON(KEYS.site, []);
  return Array.isArray(data) ? data : [];
}

async function getVisitors() {
  const data = await readJSON(KEYS.visitors, []);
  return Array.isArray(data) ? data : [];
}

async function getCategories() {
  const data = await readJSON(KEYS.categories, []);
  return Array.isArray(data) ? data : [];
}

async function getSettings() {
  return {
    ...DEFAULT_SETTINGS,
    ...(await readJSON(KEYS.settings, {}))
  };
}

function requireAdmin(req, res, next) {
  if (req.session && req.session.admin === true) {
    return next();
  }
  return res.status(401).json({ error: 'Admin login required.' });
}

async function requireVisitor(req, res, next) {
  try {
    const settings = await getSettings();

    if (!settings.requireVisitorLogin) {
      return next();
    }

    if (req.session && req.session.visitor) {
      return next();
    }

    return res.status(401).json({
      error: 'Please login to watch videos.'
    });
  } catch (error) {
    return sendError(res, error);
  }
}

function saveSession(req, res, data) {
  req.session.save(error => {
    if (error) {
      console.error('Session save error:', error);
      return res.status(500).json({
        error: 'Login session could not be saved.'
      });
    }
    res.json(data);
  });
}

// HEALTH CHECK

app.get('/api/health', (req, res) => {
  res.json({ status: 'ok' });
});

// ADMIN STATUS

app.get('/api/status', async (req, res) => {
  try {
    const admin = await readJSON(KEYS.admin, null);

    res.set('Cache-Control', 'no-store');
    res.json({
      setupComplete: !!admin,
      loggedIn: req.session?.admin === true
    });
  } catch (error) {
    sendError(res, error);
  }
});

// ADMIN SETUP

app.post('/api/setup', loginLimiter, async (req, res) => {
  try {
    const existing = await readJSON(KEYS.admin, null);

    if (existing) {
      return res.status(403).json({
        error: 'Admin account already exists.'
      });
    }

    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    if (username.length < 3 || password.length < 12) {
      return res.status(400).json({
        error: 'Username must be at least 3 characters and password at least 12 characters.'
      });
    }

    const passwordHash = await bcrypt.hash(password, 12);

    await writeJSON(KEYS.admin, {
      username,
      passwordHash
    });

    req.session.regenerate(error => {
      if (error) return sendError(res, error);

      req.session.admin = true;
      saveSession(req, res, { success: true });
    });
  } catch (error) {
    sendError(res, error);
  }
});

// ADMIN LOGIN

app.post('/api/login', loginLimiter, async (req, res) => {
  try {
    const admin = await readJSON(KEYS.admin, null);

    if (!admin) {
      return res.status(400).json({
        error: 'Admin setup required.'
      });
    }

    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    const validUser = username === admin.username;
    const validPassword = await bcrypt.compare(
      password,
      admin.passwordHash
    );

    if (!validUser || !validPassword) {
      return res.status(401).json({
        error: 'Incorrect username or password.'
      });
    }

    req.session.regenerate(error => {
      if (error) return sendError(res, error);

      req.session.admin = true;
      saveSession(req, res, { success: true });
    });
  } catch (error) {
    sendError(res, error);
  }
});

// ADMIN LOGOUT

app.post('/api/logout', (req, res) => {
  req.session.destroy(error => {
    if (error) {
      return res.status(500).json({ error: 'Logout failed.' });
    }

    res.clearCookie('cineflix.sid', {
      httpOnly: true,
      secure: 'auto',
      sameSite: 'lax'
    });

    res.json({ success: true });
  });
});

// VISITOR STATUS

app.get('/api/visitor/status', (req, res) => {
  res.set('Cache-Control', 'no-store');
  res.json({
    loggedIn: !!req.session?.visitor,
    visitor: req.session?.visitor
      ? {
          id: req.session.visitor.id,
          username: req.session.visitor.username
        }
      : null
  });
});

// VISITOR LOGIN

app.post('/api/visitor/login', loginLimiter, async (req, res) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    const visitors = await getVisitors();

    const visitor = visitors.find(v =>
      v.username === username && v.active !== false
    );

    if (!visitor || !await bcrypt.compare(password, visitor.passwordHash)) {
      return res.status(401).json({
        error: 'Incorrect username or password.'
      });
    }

    req.session.regenerate(error => {
      if (error) return sendError(res, error);

      req.session.visitor = {
        id: visitor.id,
        username: visitor.username
      };

      saveSession(req, res, {
        success: true,
        visitor: {
          id: visitor.id,
          username: visitor.username
        }
      });
    });
  } catch (error) {
    sendError(res, error);
  }
});

// VISITOR LOGOUT

app.post('/api/visitor/logout', (req, res) => {
  delete req.session.visitor;
  req.session.save(error => {
    if (error) return sendError(res, error);
    res.json({ success: true });
  });
});

// SETTINGS

app.get('/api/settings', async (req, res) => {
  try {
    res.json(await getSettings());
  } catch (error) {
    sendError(res, error);
  }
});

app.put('/api/settings', requireAdmin, async (req, res) => {
  try {
    const current = await getSettings();

    const updated = {
      ...current,
      requireVisitorLogin:
        req.body.requireVisitorLogin === true ||
        req.body.requireVisitorLogin === 'true'
    };

    await writeJSON(KEYS.settings, updated);
    res.json({ success: true, settings: updated });
  } catch (error) {
    sendError(res, error);
  }
});

// CATEGORIES

app.get('/api/categories', async (req, res) => {
  try {
    res.json(await getCategories());
  } catch (error) {
    sendError(res, error);
  }
});

app.post('/api/categories', requireAdmin, async (req, res) => {
  try {
    const name = String(req.body.name || '').trim();

    if (!name) {
      return res.status(400).json({ error: 'Category name required.' });
    }

    const categories = await getCategories();

    if (categories.some(c => c.name.toLowerCase() === name.toLowerCase())) {
      return res.status(409).json({ error: 'Category already exists.' });
    }

    const category = {
      id: makeId(),
      name
    };

    categories.push(category);
    await writeJSON(KEYS.categories, categories);

    res.json({ success: true, category });
  } catch (error) {
    sendError(res, error);
  }
});

app.delete('/api/categories/:id', requireAdmin, async (req, res) => {
  try {
    const categories = await getCategories();
    const updated = categories.filter(c => c.id !== req.params.id);

    await writeJSON(KEYS.categories, updated);
    res.json({ success: true });
  } catch (error) {
    sendError(res, error);
  }
});

// MOVIES LIST

app.get('/api/movies', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    res.json(await getMovies());
  } catch (error) {
    sendError(res, error);
  }
});

// MOVIE UPLOAD

app.post(
  '/api/movies',
  requireAdmin,
  upload.fields([
    { name: 'video', maxCount: 1 },
    { name: 'poster', maxCount: 1 }
  ]),
  async (req, res) => {
    try {
      const title = String(req.body.title || '').trim();

      if (!title) {
        return res.status(400).json({ error: 'Movie title required.' });
      }

      const video = req.files?.video?.[0];
      const poster = req.files?.poster?.[0];

      if (!video && !req.body.videoUrl) {
        return res.status(400).json({ error: 'Video file required.' });
      }

      const id = makeId();
      let videoKey = req.body.videoUrl || '';
      let posterKey = '';

      if (video) {
        const ext = path.extname(video.originalname) || '.mp4';
        videoKey = `media/videos/${id}${ext}`;

        await s3.send(new PutObjectCommand({
          Bucket: BUCKET,
          Key: videoKey,
          Body: video.buffer,
          ContentType: video.mimetype || 'video/mp4'
        }));
      }

      if (poster) {
        const ext = path.extname(poster.originalname) || '.jpg';
        posterKey = `media/posters/${id}${ext}`;

        await s3.send(new PutObjectCommand({
          Bucket: BUCKET,
          Key: posterKey,
          Body: poster.buffer,
          ContentType: poster.mimetype || 'image/jpeg'
        }));
      }

      const movie = {
        id,
        title,
        description: String(req.body.description || ''),
        category: String(req.body.category || ''),
        year: String(req.body.year || ''),
        duration: String(req.body.duration || ''),
        video: videoKey,
        poster: posterKey,
        createdAt: new Date().toISOString()
      };

      const movies = await getMovies();
      movies.unshift(movie);

      await writeJSON(KEYS.site, movies);

      res.json({ success: true, movie });
    } catch (error) {
      sendError(res, error);
    }
  }
);

// UPDATE MOVIE

app.put('/api/movies/:id', requireAdmin, async (req, res) => {
  try {
    const movies = await getMovies();
    const index = movies.findIndex(m => m.id === req.params.id);

    if (index === -1) {
      return res.status(404).json({ error: 'Movie not found.' });
    }

    const allowed = [
      'title',
      'description',
      'category',
      'year',
      'duration'
    ];

    for (const field of allowed) {
      if (req.body[field] !== undefined) {
        movies[index][field] = String(req.body[field]);
      }
    }

    await writeJSON(KEYS.site, movies);

    res.json({ success: true, movie: movies[index] });
  } catch (error) {
    sendError(res, error);
  }
});

// DELETE MOVIE

app.delete('/api/movies/:id', requireAdmin, async (req, res) => {
  try {
    const movies = await getMovies();
    const movie = movies.find(m => m.id === req.params.id);

    if (!movie) {
      return res.status(404).json({ error: 'Movie not found.' });
    }

    for (const key of [movie.video, movie.poster]) {
      if (key && key.startsWith('media/')) {
        try {
          await s3.send(new DeleteObjectCommand({
            Bucket: BUCKET,
            Key: key
          }));
        } catch (error) {
          console.error('Media delete error:', error);
        }
      }
    }

    await writeJSON(
      KEYS.site,
      movies.filter(m => m.id !== req.params.id)
    );

    res.json({ success: true });
  } catch (error) {
    sendError(res, error);
  }
});

// ADMIN VISITOR MANAGEMENT

app.get('/api/admin/visitors', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();

    res.json(visitors.map(v => ({
      id: v.id,
      username: v.username,
      active: v.active !== false,
      createdAt: v.createdAt
    })));
  } catch (error) {
    sendError(res, error);
  }
});

app.post('/api/admin/visitors', requireAdmin, async (req, res) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    if (username.length < 3 || password.length < 6) {
      return res.status(400).json({
        error: 'Username must be at least 3 characters and password at least 6 characters.'
      });
    }

    const visitors = await getVisitors();

    if (visitors.some(v => v.username.toLowerCase() === username.toLowerCase())) {
      return res.status(409).json({ error: 'Username already exists.' });
    }

    const visitor = {
      id: makeId(),
      username,
      passwordHash: await bcrypt.hash(password, 12),
      active: true,
      createdAt: new Date().toISOString()
    };

    visitors.push(visitor);
    await writeJSON(KEYS.visitors, visitors);

    res.json({
      success: true,
      visitor: {
        id: visitor.id,
        username: visitor.username,
        active: true
      }
    });
  } catch (error) {
    sendError(res, error);
  }
});

app.put('/api/admin/visitors/:id', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();
    const visitor = visitors.find(v => v.id === req.params.id);

    if (!visitor) {
      return res.status(404).json({ error: 'Visitor not found.' });
    }

    if (req.body.active !== undefined) {
      visitor.active = req.body.active === true ||
        req.body.active === 'true';
    }

    if (req.body.password) {
      visitor.passwordHash = await bcrypt.hash(
        String(req.body.password),
        12
      );
    }

    await writeJSON(KEYS.visitors, visitors);
    res.json({ success: true });
  } catch (error) {
    sendError(res, error);
  }
});

app.delete('/api/admin/visitors/:id', requireAdmin, async (req, res) => {
  try {
    const visitors = await getVisitors();

    await writeJSON(
      KEYS.visitors,
      visitors.filter(v => v.id !== req.params.id)
    );

    res.json({ success: true });
  } catch (error) {
    sendError(res, error);
  }
});

// STREAM VIDEO AND POSTER FROM TIGRIS

app.get('/media/:type/:filename', requireVisitor, async (req, res) => {
  try {
    const type = req.params.type;
    const filename = req.params.filename;

    if (!['videos', 'posters'].includes(type)) {
      return res.sendStatus(404);
    }

    if (
      filename.includes('/') ||
      filename.includes('..') ||
      filename.includes('\\')
    ) {
      return res.sendStatus(400);
    }

    const key = `media/${type}/${filename}`;

    const result = await s3.send(new GetObjectCommand({
      Bucket: BUCKET,
      Key: key
    }));

    res.setHeader(
      'Content-Type',
      result.ContentType || (
        type === 'videos' ? 'video/mp4' : 'image/jpeg'
      )
    );

    if (result.ContentLength) {
      res.setHeader('Content-Length', result.ContentLength);
    }

    res.setHeader('Accept-Ranges', 'bytes');
    res.setHeader('Cache-Control', 'private, max-age=3600');

    result.Body.pipe(res);
  } catch (error) {
    if (
      error.name === 'NoSuchKey' ||
      error.name === 'NotFound' ||
      error.$metadata?.httpStatusCode === 404
    ) {
      return res.status(404).send('Media not found.');
    }

    sendError(res, error);
  }
});

// 404 API

app.use('/api', (req, res) => {
  res.status(404).json({ error: 'API endpoint not found.' });
});

// START SERVER

app.listen(PORT, () => {
  console.log(`CineFlix running on port ${PORT}`);
});
