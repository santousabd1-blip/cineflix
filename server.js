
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
  DeleteObjectCommand,
  HeadObjectCommand
} = require('@aws-sdk/client-s3');

const app = express();
const PORT = process.env.PORT || 3000;
const BUCKET = process.env.S3_BUCKET || 'cineflix-media';

if (!process.env.SESSION_SECRET) {
  throw new Error('SESSION_SECRET environment variable is missing.');
}

if (
  !process.env.AWS_ACCESS_KEY_ID ||
  !process.env.AWS_SECRET_ACCESS_KEY ||
  !process.env.AWS_ENDPOINT_URL_S3
) {
  throw new Error('Tigris environment variables are missing.');
}

const s3 = new S3Client({
  region: process.env.AWS_REGION || 'auto',
  endpoint: process.env.AWS_ENDPOINT_URL_S3,
  credentials: {
    accessKeyId: process.env.AWS_ACCESS_KEY_ID,
    secretAccessKey: process.env.AWS_SECRET_ACCESS_KEY
  }
});

// Tigris object locations
const VIDEO_PREFIX = 'media/videos/';
const POSTER_PREFIX = 'media/posters/';

const DB_KEY = 'cineflix/site.json';
const ADMIN_KEY = 'cineflix/admin.json';
const VISITOR_KEY = 'cineflix/visitors.json';
const SESSION_PREFIX = 'cineflix/sessions/';

app.disable('x-powered-by');
app.set('trust proxy', 1);

app.use(helmet({ contentSecurityPolicy: false }));
app.use(express.json({ limit: '2mb' }));

// ---------- Tigris JSON helpers ----------

async function getObject(key) {
  try {
    const result = await s3.send(new GetObjectCommand({
      Bucket: BUCKET,
      Key: key
    }));

    return await result.Body.transformToByteArray();
  } catch (error) {
    if (
      error.name === 'NoSuchKey' ||
      error.name === 'NotFound' ||
      error.$metadata?.httpStatusCode === 404
    ) {
      return null;
    }
    throw error;
  }
}

async function readJson(key, fallback = null) {
  const data = await getObject(key);
  if (!data) return fallback;

  try {
    return JSON.parse(Buffer.from(data).toString('utf8'));
  } catch {
    throw new Error('Invalid JSON file: ' + key);
  }
}

async function writeJson(key, value) {
  await s3.send(new PutObjectCommand({
    Bucket: BUCKET,
    Key: key,
    Body: JSON.stringify(value, null, 2),
    ContentType: 'application/json'
  }));
}

async function objectExists(key) {
  try {
    await s3.send(new HeadObjectCommand({
      Bucket: BUCKET,
      Key: key
    }));
    return true;
  } catch (error) {
    if (error.$metadata?.httpStatusCode === 404 ||
        error.name === 'NotFound') return false;
    throw error;
  }
}

// Try known database locations without overwriting old files.
async function getDatabase() {
  const keys = [
    DB_KEY,
    'cineflix/movies.json',
    'media/site.json',
    'site.json',
    'movies.json'
  ];

  for (const key of keys) {
    const data = await readJson(key, null);
    if (data && Array.isArray(data.movies)) {
      return { key, data };
    }
  }

  return {
    key: DB_KEY,
    data: { movies: [] }
  };
}

async function getAdmin() {
  const keys = [ADMIN_KEY, 'admin.json'];

  for (const key of keys) {
    const data = await readJson(key, null);
    if (data && data.passwordHash) {
      return { key, data };
    }
  }

  return { key: ADMIN_KEY, data: null };
}

async function getVisitors() {
  const data = await readJson(VISITOR_KEY, []);
  return Array.isArray(data) ? data : [];
}

// ---------- Persistent Tigris session store ----------

class TigrisSessionStore extends session.Store {
  key(sid) {
    return SESSION_PREFIX + encodeURIComponent(sid) + '.json';
  }

  get(sid, callback) {
    readJson(this.key(sid), null)
      .then(data => callback(null, data))
      .catch(error => callback(error));
  }

  set(sid, sess, callback) {
    writeJson(this.key(sid), sess)
      .then(() => callback && callback(null))
      .catch(error => callback && callback(error));
  }

  destroy(sid, callback) {
    s3.send(new DeleteObjectCommand({
      Bucket: BUCKET,
      Key: this.key(sid)
    }))
      .then(() => callback && callback(null))
      .catch(error => callback && callback(error));
  }

  touch(sid, sess, callback) {
    this.set(sid, sess, callback);
  }
}

app.use(session({
  name: 'cineflix.sid',
  secret: process.env.SESSION_SECRET,
  store: new TigrisSessionStore(),
  resave: false,
  saveUninitialized: false,
  rolling: true,
  cookie: {
    httpOnly: true,
    secure: true,
    sameSite: 'lax',
    maxAge: 7 * 24 * 60 * 60 * 1000
  }
}));

// ---------- Authentication ----------

function requireAdmin(req, res, next) {
  if (req.session?.admin === true) return next();
  return res.status(401).json({ error: 'Admin login required.' });
}

function requireVisitor(req, res, next) {
  if (req.session?.admin === true || req.session?.visitor) {
    return next();
  }
  return res.status(401).json({ error: 'Visitor login required.' });
}

const loginLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  limit: 10,
  standardHeaders: true,
  legacyHeaders: false
});

// ---------- Admin setup and login ----------

app.get('/api/status', async (req, res, next) => {
  try {
    const admin = await getAdmin();

    res.json({
      setupComplete: !!admin.data,
      loggedIn: req.session?.admin === true,
      username: 'Shanto'
    });
  } catch (error) {
    next(error);
  }
});

app.post('/api/setup', loginLimiter, async (req, res, next) => {
  try {
    const existing = await getAdmin();

    if (existing.data) {
      return res.status(403).json({
        error: 'Admin account already exists.'
      });
    }

    const password = String(req.body.password || '');

    if (password.length < 12) {
      return res.status(400).json({
        error: 'Password must have at least 12 characters.'
      });
    }

    const passwordHash = await bcrypt.hash(password, 12);

    await writeJson(ADMIN_KEY, {
      username: 'Shanto',
      passwordHash,
      createdAt: new Date().toISOString()
    });

    req.session.admin = true;

    req.session.save(error => {
      if (error) return next(error);
      res.json({ ok: true });
    });
  } catch (error) {
    next(error);
  }
});

app.post('/api/login', loginLimiter, async (req, res, next) => {
  try {
    const admin = await getAdmin();

    if (!admin.data) {
      return res.status(400).json({
        error: 'Admin account has not been created.'
      });
    }

    const username = String(req.body.username || '');
    const password = String(req.body.password || '');

    const valid =
      username === admin.data.username &&
      await bcrypt.compare(password, admin.data.passwordHash);

    if (!valid) {
      return res.status(401).json({
        error: 'Incorrect username or password.'
      });
    }

    req.session.regenerate(error => {
      if (error) return next(error);

      req.session.admin = true;

      req.session.save(saveError => {
        if (saveError) return next(saveError);
        res.json({ ok: true });
      });
    });
  } catch (error) {
    next(error);
  }
});

app.post('/api/logout', (req, res) => {
  req.session.destroy(() => {
    res.clearCookie('cineflix.sid');
    res.json({ ok: true });
  });
});

// ---------- Visitor accounts ----------

app.get('/api/visitor/status', (req, res) => {
  res.json({
    loggedIn: !!req.session?.visitor,
    username: req.session?.visitor?.username || ''
  });
});

app.post('/api/visitor/login', loginLimiter, async (req, res, next) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    const visitors = await getVisitors();

    const visitor = visitors.find(v => v.username === username);

    if (!visitor || !await bcrypt.compare(password, visitor.passwordHash)) {
      return res.status(401).json({
        error: 'Incorrect username or password.'
      });
    }

    if (visitor.active === false) {
      return res.status(403).json({
        error: 'This account is disabled.'
      });
    }

    req.session.regenerate(error => {
      if (error) return next(error);

      req.session.visitor = {
        id: visitor.id,
        username: visitor.username
      };

      req.session.save(saveError => {
        if (saveError) return next(saveError);
        res.json({ ok: true });
      });
    });
  } catch (error) {
    next(error);
  }
});

app.post('/api/visitor/logout', (req, res) => {
  req.session.destroy(() => {
    res.clearCookie('cineflix.sid');
    res.json({ ok: true });
  });
});

app.get('/api/admin/visitors', requireAdmin, async (req, res, next) => {
  try {
    const visitors = await getVisitors();

    res.json(visitors.map(v => ({
      id: v.id,
      username: v.username,
      active: v.active !== false,
      createdAt: v.createdAt
    })));
  } catch (error) {
    next(error);
  }
});

app.post('/api/admin/visitors', requireAdmin, async (req, res, next) => {
  try {
    const username = String(req.body.username || '').trim();
    const password = String(req.body.password || '');

    if (!/^[a-zA-Z0-9_-]{3,30}$/.test(username)) {
      return res.status(400).json({
        error: 'Username must be 3-30 letters, numbers, _ or -.'
      });
    }

    if (password.length < 8) {
      return res.status(400).json({
        error: 'Password must have at least 8 characters.'
      });
    }

    const visitors = await getVisitors();

    if (visitors.some(v => v.username === username)) {
      return res.status(409).json({
        error: 'Username already exists.'
      });
    }

    const visitor = {
      id: crypto.randomUUID(),
      username,
      passwordHash: await bcrypt.hash(password, 12),
      active: true,
      createdAt: new Date().toISOString()
    };

    visitors.push(visitor);
    await writeJson(VISITOR_KEY, visitors);

    res.json({
      ok: true,
      visitor: {
        id: visitor.id,
        username: visitor.username,
        active: true
      }
    });
  } catch (error) {
    next(error);
  }
});

app.delete('/api/admin/visitors/:id', requireAdmin, async (req, res, next) => {
  try {
    let visitors = await getVisitors();

    visitors = visitors.filter(v => v.id !== req.params.id);

    await writeJson(VISITOR_KEY, visitors);

    res.json({ ok: true });
  } catch (error) {
    next(error);
  }
});

// ---------- Movies ----------

app.get('/api/movies', async (req, res, next) => {
  try {
    const { data } = await getDatabase();
    res.json(data.movies || []);
  } catch (error) {
    next(error);
  }
});

const upload = multer({
  storage: multer.memoryStorage(),
  limits: {
    fileSize: 2 * 1024 * 1024 * 1024,
    files: 2
  }
});

function safeFileName(name) {
  return path.basename(name)
    .replace(/[^a-zA-Z0-9._-]/g, '_')
    .slice(0, 100);
}

app.post(
  '/api/movies',
  requireAdmin,
  upload.fields([
    { name: 'video', maxCount: 1 },
    { name: 'poster', maxCount: 1 }
  ]),
  async (req, res, next) => {
    try {
      const title = String(req.body.title || '').trim();
      const description = String(req.body.description || '').trim();
      const genre = String(
        req.body.genre || req.body.category || 'Other'
      ).trim();

      const video = req.files?.video?.[0];
      const poster = req.files?.poster?.[0];

      if (!title || !video) {
        return res.status(400).json({
          error: 'Movie title and video are required.'
        });
      }

      if (!/^video\/(mp4|webm|quicktime)$/.test(video.mimetype)) {
        return res.status(400).json({
          error: 'Please upload an MP4 or WebM video.'
        });
      }

      const id = crypto.randomUUID();
      const videoName = id + '-' + safeFileName(video.originalname);
      const videoKey = VIDEO_PREFIX + videoName;

      await s3.send(new PutObjectCommand({
        Bucket: BUCKET,
        Key: videoKey,
        Body: video.buffer,
        ContentType: video.mimetype
      }));

      let posterUrl = '';

      if (poster) {
        if (!/^image\/(jpeg|png|webp)$/.test(poster.mimetype)) {
          return res.status(400).json({
            error: 'Poster must be JPG, PNG or WebP.'
          });
        }

        const posterName = id + '-' + safeFileName(poster.originalname);
        const posterKey = POSTER_PREFIX + posterName;

        await s3.send(new PutObjectCommand({
          Bucket: BUCKET,
          Key: posterKey,
          Body: poster.buffer,
          ContentType: poster.mimetype
        }));

        posterUrl = '/media/posters/' + encodeURIComponent(posterName);
      }

      const { key, data } = await getDatabase();

      const movie = {
        id,
        title,
        description,
        genre,
        videoUrl: '/media/videos/' + encodeURIComponent(videoName),
        posterUrl,
        createdAt: new Date().toISOString()
      };

      data.movies = data.movies || [];
      data.movies.unshift(movie);

      await writeJson(key, data);

      res.json({ ok: true, movie });
    } catch (error) {
      next(error);
    }
  }
);

app.delete('/api/movies/:id', requireAdmin, async (req, res, next) => {
  try {
    const { key, data } = await getDatabase();

    const movie = (data.movies || []).find(
      m => m.id === req.params.id
    );

    if (!movie) {
      return res.status(404).json({
        error: 'Movie not found.'
      });
    }

    // Only remove files belonging to this movie.
    // Never delete an entire folder or bucket.
    for (const url of [movie.videoUrl, movie.posterUrl]) {
      if (!url) continue;

      const match = url.match(/^\/media\/(videos|posters)\/([^/]+)$/);
      if (!match) continue;

      const prefix = match[1] === 'videos'
        ? VIDEO_PREFIX
        : POSTER_PREFIX;

      const filename = decodeURIComponent(match[2]);

      await s3.send(new DeleteObjectCommand({
        Bucket: BUCKET,
        Key: prefix + filename
      }));
    }

    data.movies = data.movies.filter(m => m.id !== req.params.id);
    await writeJson(key, data);

    res.json({ ok: true });
  } catch (error) {
    next(error);
  }
});

// ---------- Protected media with HTTP Range support ----------

app.get('/media/:type/:filename', requireVisitor, async (req, res, next) => {
  try {
    const type = req.params.type;

    if (type !== 'videos' && type !== 'posters') {
      return res.sendStatus(404);
    }

    const filename = path.basename(req.params.filename);

    if (filename !== req.params.filename) {
      return res.sendStatus(400);
    }

    const key = (type === 'videos' ? VIDEO_PREFIX : POSTER_PREFIX) + filename;

    const head = await s3.send(new HeadObjectCommand({
      Bucket: BUCKET,
      Key: key
    }));

    const size = Number(head.ContentLength || 0);
    const contentType = head.ContentType ||
      (type === 'videos' ? 'video/mp4' : 'image/jpeg');

    res.setHeader('Accept-Ranges', 'bytes');
    res.setHeader('Content-Type', contentType);
    res.setHeader('Cache-Control', 'private, max-age=3600');

    const range = req.headers.range;

    if (range && type === 'videos') {
      const match = range.match(/^bytes=(\d*)-(\d*)$/);

      if (!match) {
        res.setHeader('Content-Range', `bytes */${size}`);
        return res.sendStatus(416);
      }

      let start;
      let end;

      if (match[1] === '') {
        const suffixLength = Number(match[2]);
        start = Math.max(0, size - suffixLength);
        end = size - 1;
      } else {
        start = Number(match[1]);
        end = match[2] ? Number(match[2]) : size - 1;
      }

      if (start >= size || start > end) {
        res.setHeader('Content-Range', `bytes */${size}`);
        return res.sendStatus(416);
      }

      end = Math.min(end, size - 1);

      const result = await s3.send(new GetObjectCommand({
        Bucket: BUCKET,
        Key: key,
        Range: `bytes=${start}-${end}`
      }));

      res.status(206);
      res.setHeader('Content-Range', `bytes ${start}-${end}/${size}`);
      res.setHeader('Content-Length', end - start + 1);

      result.Body.pipe(res);
      return;
    }

    const result = await s3.send(new GetObjectCommand({
      Bucket: BUCKET,
      Key: key
    }));

    res.setHeader('Content-Length', size);

    if (type === 'videos') {
      res.setHeader('Content-Disposition', 'inline');
    }

    result.Body.pipe(res);
  } catch (error) {
    if (error.$metadata?.httpStatusCode === 404 ||
        error.name === 'NotFound') {
      return res.sendStatus(404);
    }
    next(error);
  }
});

// ---------- Error handler ----------

app.use((error, req, res, next) => {
  console.error('CineFlix error:', error);

  if (res.headersSent) return next(error);

  if (error instanceof multer.MulterError) {
    return res.status(400).json({ error: error.message });
  }

  res.status(500).json({
    error: 'Server error. Please check Render logs.'
  });
});

app.listen(PORT, () => {
  console.log('CineFlix Tigris server running on port ' + PORT);
});
