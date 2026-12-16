
const express = require('express');
const session = require('express-session');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const multer = require('multer');
const bcrypt = require('bcryptjs');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const {
  S3Client,
  PutObjectCommand,
  GetObjectCommand,
  DeleteObjectCommand
} = require('@aws-sdk/client-s3');

const app = express();
app.set('trust proxy', 1);

const PORT = process.env.PORT || 3000;
const ROOT = __dirname;
const TEMP = '/tmp/cineflix-uploads';

fs.mkdirSync(TEMP, { recursive: true });

if (
  !process.env.AWS_ACCESS_KEY_ID ||
  !process.env.AWS_SECRET_ACCESS_KEY ||
  !process.env.AWS_ENDPOINT_URL_S3 ||
  !process.env.S3_BUCKET ||
  !process.env.SESSION_SECRET
) {
  throw new Error('Required environment variables are missing.');
}

const s3 = new S3Client({
  endpoint: process.env.AWS_ENDPOINT_URL_S3,
  region: process.env.AWS_REGION || 'auto',
  credentials: {
    accessKeyId: process.env.AWS_ACCESS_KEY_ID,
    secretAccessKey: process.env.AWS_SECRET_ACCESS_KEY
  }
});

const BUCKET = process.env.S3_BUCKET;

const KEYS = {
  site: 'cineflix/site.json',
  admin: 'cineflix/admin.json'
};

app.use(helmet({
  contentSecurityPolicy: false,
  crossOriginEmbedderPolicy: false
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
  limit: 10,
  standardHeaders: 'draft-7',
  legacyHeaders: false,
  message: { error: 'Too many login attempts. Try again later.' }
});

function isMissing(error) {
  return error.name === 'NoSuchKey' ||
    error.name === 'NotFound' ||
    error.$metadata?.httpStatusCode === 404;
}

async function getJson(key, fallback) {
  try {
    const result = await s3.send(new GetObjectCommand({
      Bucket: BUCKET,
      Key: key
    }));

    const text = await result.Body.transformToString();
    return JSON.parse(text);
  } catch (error) {
    if (isMissing(error)) return fallback;
    throw error;
  }
}

async function putJson(key, value) {
  await s3.send(new PutObjectCommand({
    Bucket: BUCKET,
    Key: key,
    Body: JSON.stringify(value),
    ContentType: 'application/json; charset=utf-8'
  }));
}

async function getMovies() {
  const data = await getJson(KEYS.site, { movies: [] });
  return Array.isArray(data.movies) ? data.movies : [];
}

async function saveMovies(movies) {
  await putJson(KEYS.site, { movies });
}

async function getAdmin() {
  return getJson(KEYS.admin, null);
}

function requireAdmin(req, res, next) {
  if (!req.session || !req.session.isAdmin) {
    return res.status(401).json({ error: 'Please log in first.' });
  }
  next();
}

function cleanFile(file) {
  if (file && file.path) {
    fs.promises.unlink(file.path).catch(() => {});
  }
}

function makeFilename(file) {
  const ext = path.extname(file.originalname).toLowerCase();
  return crypto.randomUUID() + ext;
}

async function uploadToStorage(file, folder) {
  if (!file) return null;

  const filename = makeFilename(file);
  const key = `media/${folder}/${filename}`;

  await s3.send(new PutObjectCommand({
    Bucket: BUCKET,
    Key: key,
    Body: fs.createReadStream(file.path),
    ContentLength: file.size,
    ContentType: file.mimetype
  }));

  return `/media/${folder}/${filename}`;
}

const storage = multer.diskStorage({
  destination: (req, file, cb) => cb(null, TEMP),
  filename: (req, file, cb) => cb(null, crypto.randomUUID())
});

const upload = multer({
  storage,
  limits: {
    fileSize: 2 * 1024 * 1024 * 1024,
    files: 2
  },
  fileFilter: (req, file, cb) => {
    if (file.fieldname === 'video') {
      return cb(null, [
        'video/mp4',
        'video/webm',
        'video/quicktime'
      ].includes(file.mimetype));
    }

    if (file.fieldname === 'poster') {
      return cb(null, [
        'image/jpeg',
        'image/png',
        'image/webp'
      ].includes(file.mimetype));
    }

    cb(null, false);
  }
});

// Admin status
app.get('/api/status', async (req, res) => {
  try {
    const admin = await getAdmin();

    res.json({
      setupComplete: !!admin,
      loggedIn: !!req.session.isAdmin
    });
  } catch (error) {
    console.error('Status error:', error);
    res.status(500).json({ error: 'Storage connection failed.' });
  }
});

// First-time admin setup
app.post('/api/setup', async (req, res) => {
  try {
    const existing = await getAdmin();

    if (existing) {
      return res.status(403).json({
        error: 'Admin account already exists.'
      });
    }

    const password = String(req.body.password || '');

    if (password.length < 12) {
      return res.status(400).json({
        error: 'Password must be at least 12 characters.'
      });
    }

    const hash = await bcrypt.hash(password, 12);

    await putJson(KEYS.admin, {
      username: 'Shanto',
      password: hash
    });

    req.session.isAdmin = true;

    req.session.save(error => {
      if (error) {
        console.error(error);
        return res.status(500).json({
          error: 'Account created, but session could not be saved.'
        });
      }

      res.json({ success: true });
    });
  } catch (error) {
    console.error('Setup error:', error);
    res.status(500).json({ error: 'Admin setup failed.' });
  }
});

// Admin login
app.post('/api/login', loginLimiter, async (req, res) => {
  try {
    const username = String(req.body.username || '');
    const password = String(req.body.password || '');
    const admin = await getAdmin();

    if (
      !admin ||
      username !== 'Shanto' ||
      !(await bcrypt.compare(password, admin.password))
    ) {
      return res.status(401).json({
        error: 'Incorrect username or password.'
      });
    }

    req.session.regenerate(error => {
      if (error) {
        return res.status(500).json({ error: 'Login failed.' });
      }

      req.session.isAdmin = true;

      req.session.save(saveError => {
        if (saveError) {
          return res.status(500).json({
            error: 'Could not save login session.'
          });
        }

        res.json({ success: true });
      });
    });
  } catch (error) {
    console.error('Login error:', error);
    res.status(500).json({ error: 'Login failed.' });
  }
});

// Logout
app.post('/api/logout', (req, res) => {
  req.session.destroy(error => {
    if (error) {
      return res.status(500).json({ error: 'Logout failed.' });
    }

    res.clearCookie('cineflix.sid');
    res.json({ success: true });
  });
});

// Public movie list
app.get('/api/movies', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    res.json(await getMovies());
  } catch (error) {
    console.error('Movie list error:', error);
    res.status(500).json({ error: 'Could not load movies.' });
  }
});

// Upload movie
app.post(
  '/api/movies',
  requireAdmin,
  upload.fields([
    { name: 'video', maxCount: 1 },
    { name: 'poster', maxCount: 1 }
  ]),
  async (req, res) => {
    const video = req.files?.video?.[0];
    const poster = req.files?.poster?.[0];

    try {
      if (!video) {
        return res.status(400).json({
          error: 'Please select a valid video file.'
        });
      }

      const title = String(req.body.title || '').trim();

      if (!title || title.length > 100) {
        return res.status(400).json({
          error: 'Please enter a valid movie title.'
        });
      }

      const videoUrl = await uploadToStorage(video, 'videos');
      const posterUrl = await uploadToStorage(poster, 'posters');

      const movies = await getMovies();

      const movie = {
        id: crypto.randomUUID(),
        title,
        genre: String(req.body.genre || '').slice(0, 40),
        description: String(req.body.description || '').slice(0, 1000),
        videoUrl,
        posterUrl,
        createdAt: new Date().toISOString()
      };

      movies.unshift(movie);
      await saveMovies(movies);

      res.json({ success: true, movie });
    } catch (error) {
      console.error('Upload error:', error);
      res.status(500).json({
        error: 'Movie upload failed. Please try again.'
      });
    } finally {
      cleanFile(video);
      cleanFile(poster);
    }
  }
);


// Edit movie details and poster
app.put(
  '/api/movies/:id',
  requireAdmin,
  upload.fields([
    { name: 'poster', maxCount: 1 }
  ]),
  async (req, res) => {
    const poster = req.files?.poster?.[0];

    try {
      const movies = await getMovies();
      const index = movies.findIndex(
        m => m.id === req.params.id
      );

      if (index === -1) {
        return res.status(404).json({
          error: 'Movie not found.'
        });
      }

      const movie = movies[index];

      const title = String(req.body.title || '').trim();

      if (!title || title.length > 100) {
        return res.status(400).json({
          error: 'Please enter a valid movie title.'
        });
      }

      movie.title = title;
      movie.genre = String(req.body.genre || '').slice(0, 40);
      movie.description = String(req.body.description || '').slice(0, 1000);

      let oldPoster = null;

      if (poster) {
        const newPosterUrl = await uploadToStorage(poster, 'posters');
        oldPoster = movie.posterUrl;
        movie.posterUrl = newPosterUrl;
      }

      movie.updatedAt = new Date().toISOString();

      await saveMovies(movies);

      if (oldPoster) {
        const match = oldPoster.match(
          /^\/media\/posters\/([a-zA-Z0-9-]+\.[a-zA-Z0-9]+)$/
        );

        if (match) {
          await s3.send(new DeleteObjectCommand({
            Bucket: BUCKET,
            Key: `media/posters/${match[1]}`
          })).catch(console.error);
        }
      }

      res.json({ success: true, movie });

    } catch (error) {
      console.error('Edit movie error:', error);
      res.status(500).json({
        error: 'Could not update movie.'
      });
    } finally {
      cleanFile(poster);
    }
  }
);


// Delete movie
app.delete('/api/movies/:id', requireAdmin, async (req, res) => {
  try {
    const movies = await getMovies();
    const movie = movies.find(m => m.id === req.params.id);

    if (!movie) {
      return res.status(404).json({ error: 'Movie not found.' });
    }

    const updated = movies.filter(m => m.id !== req.params.id);
    await saveMovies(updated);

    for (const url of [movie.videoUrl, movie.posterUrl]) {
      if (!url) continue;

      const match = url.match(/^\/media\/(videos|posters)\/([a-zA-Z0-9-]+\.[a-zA-Z0-9]+)$/);

      if (match) {
        await s3.send(new DeleteObjectCommand({
          Bucket: BUCKET,
          Key: `media/${match[1]}/${match[2]}`
        })).catch(error => {
          console.error('Media delete error:', error);
        });
      }
    }

    res.json({ success: true });
  } catch (error) {
    console.error('Delete error:', error);
    res.status(500).json({ error: 'Could not delete movie.' });
  }
});

// Stream private Tigris media, including video Range requests
app.get('/media/:type/:filename', async (req, res) => {
  try {
    const { type, filename } = req.params;

    if (
      !['videos', 'posters'].includes(type) ||
      !/^[a-zA-Z0-9-]+\.[a-zA-Z0-9]+$/.test(filename)
    ) {
      return res.sendStatus(404);
    }

    const key = `media/${type}/${filename}`;
    const range = req.headers.range;

    const result = await s3.send(new GetObjectCommand({
      Bucket: BUCKET,
      Key: key,
      ...(range ? { Range: range } : {})
    }));

    if (result.ContentType) {
      res.set('Content-Type', result.ContentType);
    }

    res.set('Accept-Ranges', 'bytes');
    res.set('Cache-Control', 'public, max-age=86400');

    if (result.ContentLength !== undefined) {
      res.set('Content-Length', String(result.ContentLength));
    }

    if (result.ContentRange) {
      res.status(206);
      res.set('Content-Range', result.ContentRange);
    }

    result.Body.on('error', error => {
      console.error('Stream error:', error);
      if (!res.headersSent) res.sendStatus(500);
      else res.destroy(error);
    });

    result.Body.pipe(res);
  } catch (error) {
    if (isMissing(error)) return res.sendStatus(404);

    if (error.$metadata?.httpStatusCode === 416) {
      return res.status(416).end();
    }

    console.error('Media error:', error);
    if (!res.headersSent) res.sendStatus(500);
  }
});

// Basic health check
app.get('/health', (req, res) => {
  res.json({ status: 'ok' });
});

app.listen(PORT, () => {
  console.log(`CineFlix running on port ${PORT}`);
});
