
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
  admin: 'cineflix/admin.json',
  categories: 'cineflix/categories.json'
};

const DEFAULT_CATEGORIES = [
  'Bangla',
  'Hindi',
  'English',
  'Web Series',
  'Cartoon',
  'Other'
];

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
  return !!error && (
    error.name === 'NoSuchKey' ||
    error.name === 'NotFound' ||
    error.$metadata?.httpStatusCode === 404
  );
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

// Category management
async function getCategories() {
  const saved = await getJson(KEYS.categories, []);
  const categories = [...DEFAULT_CATEGORIES];

  if (Array.isArray(saved)) {
    for (const item of saved) {
      const name = String(item || '').trim();

      if (
        name &&
        !categories.some(
          existing => existing.toLowerCase() === name.toLowerCase()
        )
      ) {
        categories.push(name);
      }
    }
  }

  return categories;
}

async function saveCategories(categories) {
  await putJson(KEYS.categories, categories);
}

async function cleanCategory(value) {
  const name = String(value || 'Other').trim();
  const categories = await getCategories();

  return categories.find(
    item => item.toLowerCase() === name.toLowerCase()
  ) || 'Other';
}

function categorySlug(value) {
  const name = String(value || 'Other').trim();

  const slug = name
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 30);

  // Bengali or other non-Latin names get a stable folder name.
  if (!slug) {
    const hash = crypto
      .createHash('sha256')
      .update(name)
      .digest('hex')
      .slice(0, 10);

    return `category-${hash}`;
  }

  return slug;
}

function requireAdmin(req, res, next) {
  if (!req.session || !req.session.isAdmin) {
    return res.status(401).json({
      error: 'Please log in first.'
    });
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

async function uploadToStorage(file, folder, category = 'Other') {
  if (!file) return null;

  const filename = makeFilename(file);
  const slug = categorySlug(category);

  const key = `media/${folder}/${slug}/${filename}`;

  await s3.send(new PutObjectCommand({
    Bucket: BUCKET,
    Key: key,
    Body: fs.createReadStream(file.path),
    ContentLength: file.size,
    ContentType: file.mimetype
  }));

  return `/media/${folder}/${slug}/${filename}`;
}

function getStorageKeyFromUrl(url) {
  if (!url) return null;

  const match = String(url).match(
    /^\/media\/(videos|posters)\/(?:([a-z0-9-]+)\/)?([a-zA-Z0-9-]+\.[a-zA-Z0-9]+)$/
  );

  if (!match) return null;

  const folder = match[1];
  const category = match[2];
  const filename = match[3];

  return category
    ? `media/${folder}/${category}/${filename}`
    : `media/${folder}/${filename}`;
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

// Health check
app.get('/health', (req, res) => {
  res.json({ status: 'ok' });
});

// Get categories
app.get('/api/categories', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');
    res.json(await getCategories());
  } catch (error) {
    console.error('Categories error:', error);
    res.status(500).json({
      error: 'Could not load categories.'
    });
  }
});

// Create a new category / folder
app.post('/api/categories', requireAdmin, async (req, res) => {
  try {
    const name = String(req.body.name || '').trim();

    if (!name || name.length > 40) {
      return res.status(400).json({
        error: 'Category name must be 1 to 40 characters.'
      });
    }

    if (!/^[\p{L}\p{N} _-]+$/u.test(name)) {
      return res.status(400).json({
        error: 'Use letters, numbers, spaces, hyphens or underscores only.'
      });
    }

    const categories = await getCategories();

    const existing = categories.find(
      item => item.toLowerCase() === name.toLowerCase()
    );

    if (existing) {
      return res.status(409).json({
        error: 'This category already exists.'
      });
    }

    categories.push(name);
    await saveCategories(categories);

    res.json({
      success: true,
      category: name,
      categories
    });
  } catch (error) {
    console.error('Create category error:', error);
    res.status(500).json({
      error: 'Could not create category.'
    });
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
    res.status(500).json({
      error: 'Storage connection failed.'
    });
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
    res.status(500).json({
      error: 'Admin setup failed.'
    });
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
        return res.status(500).json({
          error: 'Login failed.'
        });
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
    res.status(500).json({
      error: 'Login failed.'
    });
  }
});

// Logout
app.post('/api/logout', (req, res) => {
  req.session.destroy(error => {
    if (error) {
      return res.status(500).json({
        error: 'Logout failed.'
      });
    }

    res.clearCookie('cineflix.sid');
    res.json({ success: true });
  });
});

// Public movie list
app.get('/api/movies', async (req, res) => {
  try {
    res.set('Cache-Control', 'no-store');

    const movies = await getMovies();

    const compatibleMovies = movies.map(movie => ({
      ...movie,
      category: movie.category || movie.genre || 'Other'
    }));

    res.json(compatibleMovies);
  } catch (error) {
    console.error('Movie list error:', error);
    res.status(500).json({
      error: 'Could not load movies.'
    });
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

      const category = await cleanCategory(
        req.body.category || req.body.genre
      );

      const videoUrl = await uploadToStorage(
        video,
        'videos',
        category
      );

      const posterUrl = await uploadToStorage(
        poster,
        'posters',
        category
      );

      const movies = await getMovies();

      const movie = {
        id: crypto.randomUUID(),
        title,
        category,
        genre: category,
        description: String(req.body.description || '').slice(0, 1000),
        videoUrl,
        posterUrl,
        createdAt: new Date().toISOString()
      };

      movies.unshift(movie);
      await saveMovies(movies);

      res.json({
        success: true,
        movie
      });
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

// Edit movie details, category and optional poster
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
        movie => movie.id === req.params.id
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

      const category = await cleanCategory(
        req.body.category || req.body.genre || movie.category
      );

      movie.title = title;
      movie.category = category;
      movie.genre = category;
      movie.description = String(
        req.body.description || ''
      ).slice(0, 1000);

      let oldPoster = null;

      if (poster) {
        const newPosterUrl = await uploadToStorage(
          poster,
          'posters',
          category
        );

        oldPoster = movie.posterUrl;
        movie.posterUrl = newPosterUrl;
      }

      movie.updatedAt = new Date().toISOString();

      await saveMovies(movies);

      if (oldPoster) {
        const oldKey = getStorageKeyFromUrl(oldPoster);

        if (oldKey) {
          await s3.send(new DeleteObjectCommand({
            Bucket: BUCKET,
            Key: oldKey
          })).catch(console.error);
        }
      }

      res.json({
        success: true,
        movie
      });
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

    const movie = movies.find(
      item => item.id === req.params.id
    );

    if (!movie) {
      return res.status(404).json({
        error: 'Movie not found.'
      });
    }

    const updated = movies.filter(
      item => item.id !== req.params.id
    );

    await saveMovies(updated);

    for (const url of [movie.videoUrl, movie.posterUrl]) {
      const key = getStorageKeyFromUrl(url);

      if (key) {
        await s3.send(new DeleteObjectCommand({
          Bucket: BUCKET,
          Key: key
        })).catch(error => {
          console.error('Media delete error:', error);
        });
      }
    }

    res.json({ success: true });
  } catch (error) {
    console.error('Delete error:', error);
    res.status(500).json({
      error: 'Could not delete movie.'
    });
  }
});

// Stream private Tigris media.
// Supports old URLs, category folders and HTTP Range requests.
app.get('/media/:type/*', async (req, res) => {
  try {
    const type = req.params.type;
    const parts = String(req.params[0] || '').split('/');

    if (!['videos', 'posters'].includes(type)) {
      return res.sendStatus(404);
    }

    let category = null;
    let filename = null;

    if (parts.length === 1) {
      filename = parts[0];
    } else if (parts.length === 2) {
      category = parts[0];
      filename = parts[1];
    } else {
      return res.sendStatus(404);
    }

    if (
      category &&
      !/^[a-z0-9-]{1,40}$/.test(category)
    ) {
      return res.sendStatus(404);
    }

    if (!/^[a-zA-Z0-9-]+\.[a-zA-Z0-9]+$/.test(filename)) {
      return res.sendStatus(404);
    }

    const key = category
      ? `media/${type}/${category}/${filename}`
      : `media/${type}/${filename}`;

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

      if (!res.headersSent) {
        res.sendStatus(500);
      } else {
        res.destroy(error);
      }
    });

    result.Body.pipe(res);
  } catch (error) {
    if (isMissing(error)) {
      return res.sendStatus(404);
    }

    if (error.$metadata?.httpStatusCode === 416) {
      return res.status(416).end();
    }

    console.error('Media error:', error);

    if (!res.headersSent) {
      res.sendStatus(500);
    }
  }
});

app.listen(PORT, () => {
  console.log(`CineFlix running on port ${PORT}`);
});
