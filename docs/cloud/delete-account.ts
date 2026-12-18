// SpeedCam GPS molnvalv (v10.51) – Supabase Edge Function.
// Raderar den inloggade användarens auth-konto. Kräver service-role-
// nyckeln, som ALDRIG får finnas i appen eller repot – Supabase
// injicerar den som miljövariabel i funktionen.
//
// Deploy: Supabase Dashboard → Edge Functions → New function
//   namn: delete-account, klistra in hela den här filen, Deploy.
// Appen anropar POST /functions/v1/delete-account med användarens
// sessionstoken efter att den raderat alla molnobjekt + metadata.
import { createClient } from "jsr:@supabase/supabase-js@2";

Deno.serve(async (req) => {
  const authHeader = req.headers.get("Authorization") ?? "";
  const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY")!;
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;

  // Identifiera användaren från sessionstoken (inte från body).
  const userClient = createClient(supabaseUrl, anonKey, {
    global: { headers: { Authorization: authHeader } },
  });
  const { data: { user }, error: userError } = await userClient.auth.getUser();
  if (userError || !user) {
    return Response.json({ error: "Inte inloggad" }, { status: 401 });
  }

  const admin = createClient(supabaseUrl, serviceKey);

  // Radera kvarvarande objekt i användarens mapp (säkerhetsnät om
  // appen inte hann) och metadata-raderna.
  const { data: months } = await admin.storage
    .from("evidence")
    .list(user.id, { limit: 1000 });
  for (const month of months ?? []) {
    const { data: files } = await admin.storage
      .from("evidence")
      .list(`${user.id}/${month.name}`, { limit: 1000 });
    const paths = (files ?? []).map((f) => `${user.id}/${month.name}/${f.name}`);
    if (paths.length > 0) {
      await admin.storage.from("evidence").remove(paths);
    }
  }
  await admin.from("cloud_clips").delete().eq("user_id", user.id);

  const { error: deleteError } = await admin.auth.admin.deleteUser(user.id);
  if (deleteError) {
    return Response.json({ error: deleteError.message }, { status: 500 });
  }
  return Response.json({ ok: true });
});
