// Prints SQL for the load-test users: 2,000 users, 500 rooms of 4 (half study, half waiting
// battles) and 3 friendships each. Everyone shares seed_user's password, which run.sh registers.
const USERS = 2000, PER_ROOM = 4;
const pad = (n, len) => String(n).padStart(len, "0");
const userId = (i) => `00000000-0000-4000-8000-${pad(i, 12)}`;
const roomId = (i) => `00000000-0000-4000-9000-${pad(i, 12)}`;
const rows = (n, f) => Array.from({ length: n }, (_, i) => f(i)).join(",\n");

console.log(`begin;
insert into users (id, username, email, password_hash, rating) select v.id::uuid, v.name, v.name || '@example.com', s.password_hash, v.rating
from (values ${rows(USERS, (i) => `('${userId(i)}', 'lt_${i}', ${1000 + (i % 800)})`)}) as v(id, name, rating), users s where s.username = 'seed_user';
insert into rooms (id, code, host_id, status, min_rating, max_rating, duration_minutes, kind) values
${rows(USERS / PER_ROOM, (i) => `('${roomId(i)}', 'LT${pad(i, 4)}', '${userId(i * PER_ROOM)}', 'WAITING', 800, 1200, 30, '${i % 2 ? "BATTLE" : "STUDY"}')`)};
insert into room_members (room_id, user_id) values
${rows(USERS, (i) => `('${roomId(Math.floor(i / PER_ROOM))}', '${userId(i)}')`)};
insert into friendships (requester_id, addressee_id, status) values
${rows(USERS, (i) => [7, 14, 21].map((d) => `('${userId(i)}', '${userId((i + d) % USERS)}', 'ACCEPTED')`).join(","))};
commit;
analyze;`);
