const bcrypt = require('bcryptjs');
const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const {
  S3Client,
  PutObjectCommand,
  GetObjectCommand,
  HeadObjectCommand,
  DeleteObjectCommand
} = require('@aws-sdk/client-s3');

const app = express();

app.set('trust proxy', 1);
app.disable('x-powered-by');

const PORT = process.env.PORT || 3000;
const ROOT = __dirname;
@@ -19,30 +30,42 @@ const UPLOADS = path.join(ROOT, 'uploads');
const DB_FILE = path.join(DATA, 'site.json');
const ADMIN_FILE = path.join(DATA, 'admin.json');

for (const dir of [
  DATA,
  path.join(UPLOADS, 'videos'),
  path.join(UPLOADS, 'posters')
]) {
  fs.mkdirSync(dir, { recursive: true });
}
const BUCKET = process.env.S3_BUCKET;

if (!fs.existsSync(DB_FILE)) {
  fs.writeFileSync(DB_FILE, JSON.stringify({ movies: [] }, null, 2));
if (
  !process.env.AWS_ACCESS_KEY_ID ||
  !process.env.AWS_SECRET_ACCESS_KEY ||
  !process.env.AWS_ENDPOINT_URL_S3 ||
  !BUCKET
) {
  throw new Error('Tigris environment variables are missing.');
}

function readJson(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch {
    return fallback;
const s3 = new S3Client({
  region: process.env.AWS_REGION || 'auto',
  endpoint: process.env.AWS_ENDPOINT_URL_S3,
  credentials: {
    accessKeyId: process.env.AWS_ACCESS_KEY_ID,
    secretAccessKey: process.env.AWS_SECRET_ACCESS_KEY
  }
}
});
const OBJECTS = {
  movies: 'cineflix/site.json',
  admin: 'cineflix/admin.json'
};
fs.mkdirSync(DATA, { recursive: true });
fs.mkdirSync(path.join(UPLOADS, 'videos'), { recursive: true });
fs.mkdirSync(path.join(UPLOADS, 'posters'), { recursive: true });

function writeJson(file, value) {
  const tmp = file + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(value, null, 2));
  fs.renameSync(tmp, file);
const TEMP_DIR = fs.mkdtempSync(
  path.join(os.tmpdir(), 'cineflix-')
);
function randomName(ext) {
  return Date.now() + '-' +
    crypto.randomBytes(8).toString('hex') + ext;
}

function safeName(name) {
@@ -51,16 +74,134 @@ function safeName(name) {
    .slice(0, 100);
}

function requireAdmin(req, res, next) {
  if (req.session && req.session.admin === true) {
    return next();
function contentType(name) {
  const ext = path.extname(name).toLowerCase();
  const types = {
    '.mp4': 'video/mp4',
    '.webm': 'video/webm',
    '.mov': 'video/quicktime',
    '.jpg': 'image/jpeg',
    '.jpeg': 'image/jpeg',
    '.png': 'image/png',
    '.webp': 'image/webp'
  };
  return types[ext] || 'application/octet-stream';
}
function isMissing(err) {
  return err &&
    (
      err.name === 'NoSuchKey' ||
      err.name === 'NotFound' ||
      err.$metadata?.httpStatusCode === 404
    );
}
// Tigris JSON storage
async function getJson(key, fallback = null) {
  try {
    const result = await s3.send(
      new GetObjectCommand({
        Bucket: BUCKET,
        Key: key
      })
    );
    const text = await result.Body.transformToString();
    return JSON.parse(text);
  } catch (err) {
    if (isMissing(err)) return fallback;
    throw err;
  }
  return res.status(401).json({
    error: 'Please log in as admin.'
  });
}

app.disable('x-powered-by');
async function putJson(key, value) {
  await s3.send(
    new PutObjectCommand({
      Bucket: BUCKET,
      Key: key,
      Body: JSON.stringify(value, null, 2),
      ContentType: 'application/json',
      CacheControl: 'no-store'
    })
  );
}
async function deleteObject(key) {
  if (!key) return;
  await s3.send(
    new DeleteObjectCommand({
      Bucket: BUCKET,
      Key: key
    })
  );
}
// Tigris file upload
async function uploadFile(filePath, key, type) {
  const stat = fs.statSync(filePath);
  await s3.send(
    new PutObjectCommand({
      Bucket: BUCKET,
      Key: key,
      Body: fs.createReadStream(filePath),
      ContentLength: stat.size,
      ContentType: type,
      CacheControl: 'public, max-age=31536000'
    })
  );
}
// Persistent Express sessions
class TigrisSessionStore extends session.Store {
  key(sid) {
    return 'cineflix/sessions/' +
      encodeURIComponent(sid) + '.json';
  }
  get(sid, callback) {
    getJson(this.key(sid), null)
      .then(data => {
        if (!data) return callback(null, null);
        const expires = data.cookie && data.cookie.expires
          ? new Date(data.cookie.expires).getTime()
          : 0;
        if (expires && expires <= Date.now()) {
          this.destroy(sid, () => {});
          return callback(null, null);
        }
        callback(null, data);
      })
      .catch(err => callback(err));
  }
  set(sid, data, callback) {
    putJson(this.key(sid), data)
      .then(() => callback && callback(null))
      .catch(err => callback && callback(err));
  }
  destroy(sid, callback) {
    deleteObject(this.key(sid))
      .then(() => callback && callback(null))
      .catch(err => callback && callback(err));
  }
  touch(sid, data, callback) {
    this.set(sid, data, callback);
  }
}

app.use(helmet({
  contentSecurityPolicy: false
@@ -74,6 +215,7 @@ app.use(session({
  name: 'cineflix.sid',
  secret: process.env.SESSION_SECRET ||
    'CHANGE-ME-before-deploying-cineflix-session-secret',
  store: new TigrisSessionStore(),
  resave: false,
  saveUninitialized: false,
  cookie: {
@@ -84,11 +226,6 @@ app.use(session({
  }
}));

app.use('/uploads', express.static(UPLOADS, {
  fallthrough: false,
  maxAge: '1h'
}));
app.use(express.static(path.join(ROOT, 'public')));

const loginLimiter = rateLimit({
@@ -98,35 +235,132 @@ const loginLimiter = rateLimit({
  legacyHeaders: false
});

app.get('/api/status', (req, res) => {
  res.set('Cache-Control', 'no-store');
function requireAdmin(req, res, next) {
  if (req.session && req.session.admin === true) {
    return next();
  }

  res.json({
    setupComplete: fs.existsSync(ADMIN_FILE),
    loggedIn: !!(req.session && req.session.admin),
    username: 'Shanto'
  return res.status(401).json({
    error: 'Please log in as admin.'
  });
});
}

app.post('/api/setup', loginLimiter, async (req, res) => {
  if (fs.existsSync(ADMIN_FILE)) {
    return res.status(403).json({
      error: 'Admin account already exists. Setup is closed.'
    });
// Existing local files migration
async function migrateLocalData() {
  console.log('Checking old CineFlix data...');
  let movies = await getJson(OBJECTS.movies, null);
  if (!movies) {
    movies = fs.existsSync(DB_FILE)
      ? JSON.parse(fs.readFileSync(DB_FILE, 'utf8'))
      : { movies: [] };
    movies.movies = movies.movies || [];
    for (const movie of movies.movies) {
      for (const field of ['videoUrl', 'posterUrl']) {
        const url = movie[field];
        if (!url || !url.startsWith('/uploads/')) continue;
        const localPath = path.join(
          ROOT,
          url.replace(/^\//, '')
        );
        if (!localPath.startsWith(UPLOADS + path.sep)) continue;
        if (!fs.existsSync(localPath)) {
          console.log('Old file not found:', path.basename(localPath));
          continue;
        }
        const isPoster = url.startsWith('/uploads/posters/');
        const folder = isPoster ? 'posters' : 'videos';
        const key = 'media/' + folder + '/' +
          path.basename(localPath);
        await uploadFile(
          localPath,
          key,
          contentType(localPath)
        );
        movie[field] = '/media/' + folder + '/' +
          path.basename(localPath);
        console.log('Migrated:', path.basename(localPath));
      }
    }
    await putJson(OBJECTS.movies, movies);
    console.log('Movie database migrated.');
  } else {
    console.log('Tigris movie database already exists.');
  }

  const password = String(req.body.password || '');
  const remoteAdmin = await getJson(OBJECTS.admin, null);

  if (password.length < 12) {
    return res.status(400).json({
      error: 'Choose a password with at least 12 characters.'
  if (!remoteAdmin && fs.existsSync(ADMIN_FILE)) {
    const oldAdmin = JSON.parse(
      fs.readFileSync(ADMIN_FILE, 'utf8')
    );
    await putJson(OBJECTS.admin, oldAdmin);
    console.log('Admin account migrated.');
  } else if (remoteAdmin) {
    console.log('Tigris admin account already exists.');
  }
  console.log('Tigris storage is ready.');
}
// Admin status
app.get('/api/status', async (req, res) => {
  try {
    const admin = await getJson(OBJECTS.admin, null);
    res.set('Cache-Control', 'no-store');
    res.json({
      setupComplete: !!admin,
      loggedIn: !!(req.session && req.session.admin),
      username: 'Shanto'
    });
  } catch (err) {
    console.error('Status error:', err);
    res.status(500).json({ error: 'Storage error.' });
  }
});

// Initial admin setup
app.post('/api/setup', loginLimiter, async (req, res) => {
  try {
    const existing = await getJson(OBJECTS.admin, null);
    if (existing) {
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
    const hash = await bcrypt.hash(password, 12);

    writeJson(ADMIN_FILE, {
    await putJson(OBJECTS.admin, {
      username: 'Shanto',
      passwordHash: hash,
      createdAt: new Date().toISOString()
@@ -154,16 +388,18 @@ app.post('/api/setup', loginLimiter, async (req, res) => {
        });
      });
    });
  } catch (err) {
    res.status(500).json({
      error: 'Setup failed.'
    });
    console.error('Setup error:', err);
    res.status(500).json({ error: 'Setup failed.' });
  }
});

// Admin login
app.post('/api/login', loginLimiter, async (req, res) => {
  try {
    const admin = readJson(ADMIN_FILE, null);
    const admin = await getJson(OBJECTS.admin, null);

    if (!admin) {
      return res.status(400).json({
@@ -206,13 +442,15 @@ app.post('/api/login', loginLimiter, async (req, res) => {
        });
      });
    });
  } catch (err) {
    res.status(500).json({
      error: 'Login failed.'
    });
    console.error('Login error:', err);
    res.status(500).json({ error: 'Login failed.' });
  }
});

// Logout
app.post('/api/logout', requireAdmin, (req, res) => {
  req.session.destroy(err => {
    if (err) {
@@ -231,28 +469,29 @@ app.post('/api/logout', requireAdmin, (req, res) => {
  });
});

app.get('/api/movies', (req, res) => {
  const db = readJson(DB_FILE, { movies: [] });
  res.json(db.movies || []);
// Movie list
app.get('/api/movies', async (req, res) => {
  try {
    const db = await getJson(OBJECTS.movies, { movies: [] });
    res.json(db.movies || []);
  } catch (err) {
    console.error('Movie list error:', err);
    res.status(500).json({ error: 'Could not load movies.' });
  }
});

// Upload handling: temporary disk, permanent Tigris
const storage = multer.diskStorage({
  destination: (req, file, cb) => {
    cb(
      null,
      file.fieldname === 'poster'
        ? path.join(UPLOADS, 'posters')
        : path.join(UPLOADS, 'videos')
    );
  },
  destination: (req, file, cb) => cb(null, TEMP_DIR),

  filename: (req, file, cb) => {
    cb(
      null,
      Date.now() + '-' +
      Math.random().toString(36).slice(2, 9) +
      path.extname(safeName(file.originalname)).toLowerCase()
    );
    const ext = path.extname(
      safeName(file.originalname)
    ).toLowerCase();
    cb(null, randomName(ext));
  }
});

@@ -277,85 +516,221 @@ const upload = multer({
  }
});

// Add movie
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
  async (req, res) => {
    const uploadedKeys = [];

    if (!title || !req.files || !req.files.video || !req.files.video[0]) {
      return res.status(400).json({
        error: 'Movie title and video file are required.'
    try {
      const title = String(req.body.title || '')
        .trim().slice(0, 100);
      const description = String(req.body.description || '')
        .trim().slice(0, 1000);
      const genre = String(req.body.genre || 'Other')
        .trim().slice(0, 40);
      const video = req.files?.video?.[0];
      const poster = req.files?.poster?.[0];
      if (!title || !video) {
        return res.status(400).json({
          error: 'Movie title and video file are required.'
        });
      }
      const videoKey = 'media/videos/' +
        path.basename(video.filename);
      await uploadFile(video.path, videoKey, video.mimetype);
      uploadedKeys.push(videoKey);
      let posterUrl = '';
      if (poster) {
        const posterKey = 'media/posters/' +
          path.basename(poster.filename);
        await uploadFile(
          poster.path,
          posterKey,
          poster.mimetype
        );
        uploadedKeys.push(posterKey);
        posterUrl = '/' + posterKey;
      }
      const db = await getJson(
        OBJECTS.movies,
        { movies: [] }
      );
      const movie = {
        id: Date.now().toString(36) +
          crypto.randomBytes(4).toString('hex'),
        title,
        description,
        genre,
        videoUrl: '/' + videoKey,
        posterUrl,
        createdAt: new Date().toISOString()
      };
      db.movies = db.movies || [];
      db.movies.unshift(movie);
      await putJson(OBJECTS.movies, db);
      res.json({
        ok: true,
        movie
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
    } catch (err) {
      console.error('Upload error:', err);

    db.movies.unshift(movie);
    writeJson(DB_FILE, db);
      for (const key of uploadedKeys) {
        await deleteObject(key).catch(() => {});
      }

    res.json({
      ok: true,
      movie
    });
      res.status(500).json({
        error: 'Upload failed. Please try again.'
      });
    } finally {
      for (const file of Object.values(req.files || {}).flat()) {
        fs.promises.unlink(file.path).catch(() => {});
      }
    }
  }
);

app.delete('/api/movies/:id', requireAdmin, (req, res) => {
  const db = readJson(DB_FILE, { movies: [] });
// Private bucket media streaming through the server

  const movie = (db.movies || []).find(
    m => m.id === req.params.id
  );
async function serveMedia(req, res) {
  try {
    const key = 'media/' + req.params[0];
    if (
      key.includes('..') ||
      !key.startsWith('media/videos/') &&
      !key.startsWith('media/posters/')
    ) {
      return res.sendStatus(400);
    }

  if (!movie) {
    return res.status(404).json({
      error: 'Movie not found.'
    const range = req.headers.range;
    const params = {
      Bucket: BUCKET,
      Key: key
    };
    if (range) {
      params.Range = range;
    }
    const result = await s3.send(
      new GetObjectCommand(params)
    );
    res.setHeader(
      'Content-Type',
      result.ContentType || contentType(key)
    );
    res.setHeader('Accept-Ranges', 'bytes');
    res.setHeader('Cache-Control', 'private, max-age=3600');
    if (result.ContentLength !== undefined) {
      res.setHeader('Content-Length', result.ContentLength);
    }
    if (result.ContentRange) {
      res.status(206);
      res.setHeader('Content-Range', result.ContentRange);
    }
    result.Body.pipe(res);
    result.Body.on('error', err => {
      console.error('Media stream error:', err);
      if (!res.headersSent) res.sendStatus(502);
      else res.destroy(err);
    });
  } catch (err) {
    if (isMissing(err)) {
      return res.sendStatus(404);
    }
    if (err.$metadata?.httpStatusCode === 416) {
      return res.sendStatus(416);
    }
    console.error('Media error:', err);
    if (!res.headersSent) {
      res.sendStatus(502);
    }
  }
}

  for (const url of [movie.videoUrl, movie.posterUrl]) {
    if (url && url.startsWith('/uploads/')) {
      const file = path.join(ROOT, url.replace(/^\//, ''));
app.get('/media/*', serveMedia);
// Delete movie
app.delete('/api/movies/:id', requireAdmin, async (req, res) => {
  try {
    const db = await getJson(
      OBJECTS.movies,
      { movies: [] }
    );
    const movie = (db.movies || []).find(
      m => m.id === req.params.id
    );
    if (!movie) {
      return res.status(404).json({
        error: 'Movie not found.'
      });
    }

      if (file.startsWith(UPLOADS) && fs.existsSync(file)) {
        fs.unlinkSync(file);
    for (const url of [movie.videoUrl, movie.posterUrl]) {
      if (url && url.startsWith('/media/')) {
        await deleteObject(url.slice(1));
      }
    }
  }

  db.movies = db.movies.filter(
    m => m.id !== req.params.id
  );
    db.movies = db.movies.filter(
      m => m.id !== req.params.id
    );

  writeJson(DB_FILE, db);
    await putJson(OBJECTS.movies, db);

  res.json({ ok: true });
    res.json({ ok: true });
  } catch (err) {
    console.error('Delete error:', err);
    res.status(500).json({ error: 'Delete failed.' });
  }
});

// Error handler
app.use((err, req, res, next) => {
  console.error('Server error:', err);
  if (err instanceof multer.MulterError) {
    return res.status(400).json({
      error: err.message
@@ -371,6 +746,784 @@ app.use((err, req, res, next) => {
  next();
});

app.listen(PORT, () => {
  console.log(`CineFlix running on port ${PORT}`);
// Start only after storage migration
async function start() {
  try {
    await migrateLocalData();
    app.listen(PORT, () => {
      console.log('CineFlix running on port ' + PORT);
    });
  } catch (err) {
    console.error('CineFlix startup failed:', err);
    process.exit(1);
  }
}
start();
const express = require('express');
const session = require('express-session');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const multer = require('multer');
const bcrypt = require('bcryptjs');
const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const {
  S3Client,
  PutObjectCommand,
  GetObjectCommand,
  HeadObjectCommand,
  DeleteObjectCommand
} = require('@aws-sdk/client-s3');
const app = express();
app.set('trust proxy', 1);
app.disable('x-powered-by');
const PORT = process.env.PORT || 3000;
const ROOT = __dirname;
const DATA = path.join(ROOT, 'data');
const UPLOADS = path.join(ROOT, 'uploads');
const DB_FILE = path.join(DATA, 'site.json');
const ADMIN_FILE = path.join(DATA, 'admin.json');
const BUCKET = process.env.S3_BUCKET;
if (
  !process.env.AWS_ACCESS_KEY_ID ||
  !process.env.AWS_SECRET_ACCESS_KEY ||
  !process.env.AWS_ENDPOINT_URL_S3 ||
  !BUCKET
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
const OBJECTS = {
  movies: 'cineflix/site.json',
  admin: 'cineflix/admin.json'
};
fs.mkdirSync(DATA, { recursive: true });
fs.mkdirSync(path.join(UPLOADS, 'videos'), { recursive: true });
fs.mkdirSync(path.join(UPLOADS, 'posters'), { recursive: true });
const TEMP_DIR = fs.mkdtempSync(
  path.join(os.tmpdir(), 'cineflix-')
);
function randomName(ext) {
  return Date.now() + '-' +
    crypto.randomBytes(8).toString('hex') + ext;
}
function safeName(name) {
  return String(name || 'file')
    .replace(/[^a-zA-Z0-9._-]/g, '_')
    .slice(0, 100);
}
function contentType(name) {
  const ext = path.extname(name).toLowerCase();
  const types = {
    '.mp4': 'video/mp4',
    '.webm': 'video/webm',
    '.mov': 'video/quicktime',
    '.jpg': 'image/jpeg',
    '.jpeg': 'image/jpeg',
    '.png': 'image/png',
    '.webp': 'image/webp'
  };
  return types[ext] || 'application/octet-stream';
}
function isMissing(err) {
  return err &&
    (
      err.name === 'NoSuchKey' ||
      err.name === 'NotFound' ||
      err.$metadata?.httpStatusCode === 404
    );
}
// Tigris JSON storage
async function getJson(key, fallback = null) {
  try {
    const result = await s3.send(
      new GetObjectCommand({
        Bucket: BUCKET,
        Key: key
      })
    );
    const text = await result.Body.transformToString();
    return JSON.parse(text);
  } catch (err) {
    if (isMissing(err)) return fallback;
    throw err;
  }
}
async function putJson(key, value) {
  await s3.send(
    new PutObjectCommand({
      Bucket: BUCKET,
      Key: key,
      Body: JSON.stringify(value, null, 2),
      ContentType: 'application/json',
      CacheControl: 'no-store'
    })
  );
}
async function deleteObject(key) {
  if (!key) return;
  await s3.send(
    new DeleteObjectCommand({
      Bucket: BUCKET,
      Key: key
    })
  );
}
// Tigris file upload
async function uploadFile(filePath, key, type) {
  const stat = fs.statSync(filePath);
  await s3.send(
    new PutObjectCommand({
      Bucket: BUCKET,
      Key: key,
      Body: fs.createReadStream(filePath),
      ContentLength: stat.size,
      ContentType: type,
      CacheControl: 'public, max-age=31536000'
    })
  );
}
// Persistent Express sessions
class TigrisSessionStore extends session.Store {
  key(sid) {
    return 'cineflix/sessions/' +
      encodeURIComponent(sid) + '.json';
  }
  get(sid, callback) {
    getJson(this.key(sid), null)
      .then(data => {
        if (!data) return callback(null, null);
        const expires = data.cookie && data.cookie.expires
          ? new Date(data.cookie.expires).getTime()
          : 0;
        if (expires && expires <= Date.now()) {
          this.destroy(sid, () => {});
          return callback(null, null);
        }
        callback(null, data);
      })
      .catch(err => callback(err));
  }
  set(sid, data, callback) {
    putJson(this.key(sid), data)
      .then(() => callback && callback(null))
      .catch(err => callback && callback(err));
  }
  destroy(sid, callback) {
    deleteObject(this.key(sid))
      .then(() => callback && callback(null))
      .catch(err => callback && callback(err));
  }
  touch(sid, data, callback) {
    this.set(sid, data, callback);
  }
}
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
  store: new TigrisSessionStore(),
  resave: false,
  saveUninitialized: false,
  cookie: {
    httpOnly: true,
    sameSite: 'lax',
    secure: 'auto',
    maxAge: 8 * 60 * 60 * 1000
  }
}));
app.use(express.static(path.join(ROOT, 'public')));
const loginLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  limit: 10,
  standardHeaders: true,
  legacyHeaders: false
});
function requireAdmin(req, res, next) {
  if (req.session && req.session.admin === true) {
    return next();
  }
  return res.status(401).json({
    error: 'Please log in as admin.'
  });
}
// Existing local files migration
async function migrateLocalData() {
  console.log('Checking old CineFlix data...');
  let movies = await getJson(OBJECTS.movies, null);
  if (!movies) {
    movies = fs.existsSync(DB_FILE)
      ? JSON.parse(fs.readFileSync(DB_FILE, 'utf8'))
      : { movies: [] };
    movies.movies = movies.movies || [];
    for (const movie of movies.movies) {
      for (const field of ['videoUrl', 'posterUrl']) {
        const url = movie[field];
        if (!url || !url.startsWith('/uploads/')) continue;
        const localPath = path.join(
          ROOT,
          url.replace(/^\//, '')
        );
        if (!localPath.startsWith(UPLOADS + path.sep)) continue;
        if (!fs.existsSync(localPath)) {
          console.log('Old file not found:', path.basename(localPath));
          continue;
        }
        const isPoster = url.startsWith('/uploads/posters/');
        const folder = isPoster ? 'posters' : 'videos';
        const key = 'media/' + folder + '/' +
          path.basename(localPath);
        await uploadFile(
          localPath,
          key,
          contentType(localPath)
        );
        movie[field] = '/media/' + folder + '/' +
          path.basename(localPath);
        console.log('Migrated:', path.basename(localPath));
      }
    }
    await putJson(OBJECTS.movies, movies);
    console.log('Movie database migrated.');
  } else {
    console.log('Tigris movie database already exists.');
  }
  const remoteAdmin = await getJson(OBJECTS.admin, null);
  if (!remoteAdmin && fs.existsSync(ADMIN_FILE)) {
    const oldAdmin = JSON.parse(
      fs.readFileSync(ADMIN_FILE, 'utf8')
    );
    await putJson(OBJECTS.admin, oldAdmin);
    console.log('Admin account migrated.');
  } else if (remoteAdmin) {
    console.log('Tigris admin account already exists.');
  }
  console.log('Tigris storage is ready.');
}
// Admin status
app.get('/api/status', async (req, res) => {
  try {
    const admin = await getJson(OBJECTS.admin, null);
    res.set('Cache-Control', 'no-store');
    res.json({
      setupComplete: !!admin,
      loggedIn: !!(req.session && req.session.admin),
      username: 'Shanto'
    });
  } catch (err) {
    console.error('Status error:', err);
    res.status(500).json({ error: 'Storage error.' });
  }
});
// Initial admin setup
app.post('/api/setup', loginLimiter, async (req, res) => {
  try {
    const existing = await getJson(OBJECTS.admin, null);
    if (existing) {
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
    const hash = await bcrypt.hash(password, 12);
    await putJson(OBJECTS.admin, {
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
    console.error('Setup error:', err);
    res.status(500).json({ error: 'Setup failed.' });
  }
});
// Admin login
app.post('/api/login', loginLimiter, async (req, res) => {
  try {
    const admin = await getJson(OBJECTS.admin, null);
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
    console.error('Login error:', err);
    res.status(500).json({ error: 'Login failed.' });
  }
});
// Logout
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
// Movie list
app.get('/api/movies', async (req, res) => {
  try {
    const db = await getJson(OBJECTS.movies, { movies: [] });
    res.json(db.movies || []);
  } catch (err) {
    console.error('Movie list error:', err);
    res.status(500).json({ error: 'Could not load movies.' });
  }
});
// Upload handling: temporary disk, permanent Tigris
const storage = multer.diskStorage({
  destination: (req, file, cb) => cb(null, TEMP_DIR),
  filename: (req, file, cb) => {
    const ext = path.extname(
      safeName(file.originalname)
    ).toLowerCase();
    cb(null, randomName(ext));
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
// Add movie
app.post(
  '/api/movies',
  requireAdmin,
  upload.fields([
    { name: 'video', maxCount: 1 },
    { name: 'poster', maxCount: 1 }
  ]),
  async (req, res) => {
    const uploadedKeys = [];
    try {
      const title = String(req.body.title || '')
        .trim().slice(0, 100);
      const description = String(req.body.description || '')
        .trim().slice(0, 1000);
      const genre = String(req.body.genre || 'Other')
        .trim().slice(0, 40);
      const video = req.files?.video?.[0];
      const poster = req.files?.poster?.[0];
      if (!title || !video) {
        return res.status(400).json({
          error: 'Movie title and video file are required.'
        });
      }
      const videoKey = 'media/videos/' +
        path.basename(video.filename);
      await uploadFile(video.path, videoKey, video.mimetype);
      uploadedKeys.push(videoKey);
      let posterUrl = '';
      if (poster) {
        const posterKey = 'media/posters/' +
          path.basename(poster.filename);
        await uploadFile(
          poster.path,
          posterKey,
          poster.mimetype
        );
        uploadedKeys.push(posterKey);
        posterUrl = '/' + posterKey;
      }
      const db = await getJson(
        OBJECTS.movies,
        { movies: [] }
      );
      const movie = {
        id: Date.now().toString(36) +
          crypto.randomBytes(4).toString('hex'),
        title,
        description,
        genre,
        videoUrl: '/' + videoKey,
        posterUrl,
        createdAt: new Date().toISOString()
      };
      db.movies = db.movies || [];
      db.movies.unshift(movie);
      await putJson(OBJECTS.movies, db);
      res.json({
        ok: true,
        movie
      });
    } catch (err) {
      console.error('Upload error:', err);
      for (const key of uploadedKeys) {
        await deleteObject(key).catch(() => {});
      }
      res.status(500).json({
        error: 'Upload failed. Please try again.'
      });
    } finally {
      for (const file of Object.values(req.files || {}).flat()) {
        fs.promises.unlink(file.path).catch(() => {});
      }
    }
  }
);
// Private bucket media streaming through the server
async function serveMedia(req, res) {
  try {
    const key = 'media/' + req.params[0];
    if (
      key.includes('..') ||
      !key.startsWith('media/videos/') &&
      !key.startsWith('media/posters/')
    ) {
      return res.sendStatus(400);
    }
    const range = req.headers.range;
    const params = {
      Bucket: BUCKET,
      Key: key
    };
    if (range) {
      params.Range = range;
    }
    const result = await s3.send(
      new GetObjectCommand(params)
    );
    res.setHeader(
      'Content-Type',
      result.ContentType || contentType(key)
    );
    res.setHeader('Accept-Ranges', 'bytes');
    res.setHeader('Cache-Control', 'private, max-age=3600');
    if (result.ContentLength !== undefined) {
      res.setHeader('Content-Length', result.ContentLength);
    }
    if (result.ContentRange) {
      res.status(206);
      res.setHeader('Content-Range', result.ContentRange);
    }
    result.Body.pipe(res);
    result.Body.on('error', err => {
      console.error('Media stream error:', err);
      if (!res.headersSent) res.sendStatus(502);
      else res.destroy(err);
    });
  } catch (err) {
    if (isMissing(err)) {
      return res.sendStatus(404);
    }
    if (err.$metadata?.httpStatusCode === 416) {
      return res.sendStatus(416);
    }
    console.error('Media error:', err);
    if (!res.headersSent) {
      res.sendStatus(502);
    }
  }
}
app.get('/media/*', serveMedia);
// Delete movie
app.delete('/api/movies/:id', requireAdmin, async (req, res) => {
  try {
    const db = await getJson(
      OBJECTS.movies,
      { movies: [] }
    );
    const movie = (db.movies || []).find(
      m => m.id === req.params.id
    );
    if (!movie) {
      return res.status(404).json({
        error: 'Movie not found.'
      });
    }
    for (const url of [movie.videoUrl, movie.posterUrl]) {
      if (url && url.startsWith('/media/')) {
        await deleteObject(url.slice(1));
      }
    }
    db.movies = db.movies.filter(
      m => m.id !== req.params.id
    );
    await putJson(OBJECTS.movies, db);
    res.jsn({ ok: true });
  } catch (err) {
    console.error('Delete error:', err);
    res.status(500).json({ error: 'Delete failed.' });
  }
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
// Start only after storage migration
async function start() {
  try {
    await migrateLocalData();
    app.listen(PORT, () => {
      console.log('CineFlix running on port ' + PORT);
    });
  } catch (err) {
    console.error('CineFlix startup failed:', err);
    process.exit(1);
  }
}
