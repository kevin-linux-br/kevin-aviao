package br.kevin.aviao;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class MainActivity extends Activity {
    // Sem centro falso: só mostra aviões depois que a pessoa aperta o botão
    // de localização e o aparelho entrega a própria posição.

    static final int ROTA_DESCONHECIDA = 0;
    static final int ROTA_PROCURANDO = 1;
    static final int ROTA_ACHADA = 2;
    static final int ROTA_NAO_ACHADA = 3;
    static final int ROTA_ERRO = 4;

    static final int BUSCA_CICLO = 0;   // a cada 10 s, respeita espera
    static final long CICLO_BUSCA_MS = 10000;
    // Tolerância entre fontes: cada fonte enxerga um conjunto um pouco
    // diferente de aviões. Quem uma fonte viu continua no radar por até
    // 70 s mesmo se as próximas não o virem (ele volta quando a fonte
    // dele entrar de novo na rotação, a cada ~30 s). Só sai se ficar
    // ausente além disso ou sair do raio andando.
    static final long TOLERANCIA_AUSENCIA_MS = 70000;
    // Três fontes públicas sem chave, em rotação: cada ciclo usa a
    // próxima, então cada fonte só é chamada a cada ~30 s e o limite
    // gratuito de cada uma dura muito mais (rede com IP compartilhado
    // estoura limite rápido se martelar uma fonte só).
    static final int FONTE_OPENSKY = 0;
    static final int FONTE_ADSB_LOL = 1;
    static final int FONTE_ADSB_FI = 2;
    static final String[] NOME_FONTE = {"OpenSky", "adsb.lol", "adsb.fi"};
    static final long[] PAUSA_FONTE_MS = {90000, 45000, 45000};
    static final int BUSCA_FORCAR = 1;  // raio/posição novos, agrupado
    static final int BUSCA_RETRY = 2;   // tentativa marcada após falha
    static final int BUSCA_MANUAL = 3;  // botão Atualizar, imediato

    static class Aviao {
        // Congela a estimativa quando a pessoa pausa ou o app sai da tela,
        // pra posição não dar um salto quando voltar.
        static boolean movimentoPausado = false;

        String id = ""; // código fixo do transmissor (ICAO24/hex), quando a fonte manda
        String voo = "", registro = "", tipo = "", paisOrigem = "";
        String rotaTexto = "", rotaDetalhe = "";
        int rotaEstado = ROTA_DESCONHECIDA;
        boolean rotaIncompativel = false;
        boolean callsignReal = false;
        double lat, lon, altM = -1, velKmh = -1, rumo = -1, distKm, rumoDeMim;
        boolean solo;
        long posEmMs = 0; // quando a posição lat/lon foi medida pela fonte
        long vistoEmMs = 0; // última busca em que alguma fonte viu este avião
        int rumosSuspeitos = 0; // rumos absurdos seguidos (ver mesclarAvioes)

        // Posição mostrada na tela. Ela anda continuamente pela velocidade e
        // pelo rumo transmitidos e, quando chega dado novo, desliza até a
        // posição corrigida em vez de pular de uma vez. É o que tira a
        // tremida/pulo do painel a cada atualização.
        boolean exibicaoPronta = false;
        double exibLat, exibLon, exibVelKmh = -1, exibRumo = -1;
        long ultimoQuadroMs = 0;

        String chave() {
            if (!id.isEmpty()) return "id:" + id;
            return "voo:" + voo + "|" + registro;
        }

        // Onde o dado da fonte diz que o avião está agora: posição medida
        // avançada pela velocidade/rumo até este instante (máx. 45 s, pra
        // não andar sozinho por muito tempo se a internet cair).
        double[] alvoAgora() {
            if (solo || velKmh <= 0 || rumo < 0 || posEmMs <= 0)
                return new double[]{lat, lon};
            double dt = (System.currentTimeMillis() - posEmMs) / 1000.0;
            if (dt <= 0) return new double[]{lat, lon};
            if (dt > 45) dt = 45;
            double km = velKmh / 3600.0 * dt;
            double rad = Math.toRadians(rumo);
            double dLat = km * Math.cos(rad) / 111.0;
            double dLon = km * Math.sin(rad)
                    / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(lat))));
            return new double[]{lat + dLat, lon + dLon};
        }

        void prepararExibicao() {
            double[] alvo = alvoAgora();
            exibLat = alvo[0]; exibLon = alvo[1];
            exibVelKmh = velKmh; exibRumo = rumo;
            ultimoQuadroMs = SystemClock.elapsedRealtime();
            exibicaoPronta = true;
        }

        void copiarExibicaoDe(Aviao antigo) {
            exibicaoPronta = antigo.exibicaoPronta;
            exibLat = antigo.exibLat; exibLon = antigo.exibLon;
            exibVelKmh = antigo.exibVelKmh; exibRumo = antigo.exibRumo;
            ultimoQuadroMs = antigo.ultimoQuadroMs;
            if (!exibicaoPronta) prepararExibicao();
        }

        double rumoExibido() {
            return exibicaoPronta && exibRumo >= 0 ? exibRumo : rumo;
        }

        double[] latLonAgora() {
            if (!exibicaoPronta) prepararExibicao();
            long agoraMs = SystemClock.elapsedRealtime();
            if (movimentoPausado) {
                ultimoQuadroMs = agoraMs;
                return new double[]{exibLat, exibLon};
            }
            long dtMs = agoraMs - ultimoQuadroMs;
            if (dtMs <= 0) return new double[]{exibLat, exibLon};
            // Quadro atrasado (app em segundo plano etc.): avança no máximo
            // 1 s de uma vez e a correção suave faz o resto, sem salto.
            if (dtMs > 1000) dtMs = 1000;
            double dt = dtMs / 1000.0;
            ultimoQuadroMs = agoraMs;

            // Velocidade e rumo mostrados também deslizam até os novos
            // valores, sem virada brusca do triângulo.
            double alphaVel = 1 - Math.exp(-dt / 1.5);
            if (velKmh >= 0)
                exibVelKmh = exibVelKmh < 0 ? velKmh
                        : exibVelKmh + (velKmh - exibVelKmh) * alphaVel;
            if (rumo >= 0) {
                if (exibRumo < 0) exibRumo = rumo;
                else {
                    double dif = ((rumo - exibRumo + 540) % 360) - 180;
                    // Teto de giro: avião de verdade não vira o bico
                    // de uma vez. Sem isto, um rumo errado da fonte
                    // fazia o triângulo girar e andar de ré/sideways
                    // até a correção. 12 graus por segundo ainda deixa
                    // curva fechada de avião pequeno acontecer.
                    double passo = dif * alphaVel;
                    double teto = 12.0 * dt;
                    if (passo > teto) passo = teto;
                    if (passo < -teto) passo = -teto;
                    exibRumo = (exibRumo + passo + 360) % 360;
                }
            }

            // Anda continuamente entre uma busca e outra.
            if (!solo && exibVelKmh > 0 && exibRumo >= 0) {
                double km = exibVelKmh / 3600.0 * dt;
                double rad = Math.toRadians(exibRumo);
                exibLat += km * Math.cos(rad) / 111.0;
                exibLon += km * Math.sin(rad)
                        / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(exibLat))));
            }

            // Correção suave até a posição que o dado novo indica: chega
            // perto em ~2 s deslizando, nunca pulando. Só um erro enorme
            // (dado trocado/teletransporte) encaixa direto.
            // Dado velho (avião segurado pela tolerância entre fontes,
            // ou internet caída): sem correção até um alvo congelado,
            // senão o desenho seria puxado pra trás, "de ré". Ele só
            // continua andando pela velocidade e pelo rumo.
            if (posEmMs > 0 && System.currentTimeMillis() - posEmMs > 45000)
                return new double[]{exibLat, exibLon};
            double[] alvo = alvoAgora();
            double erroLatKm = (alvo[0] - exibLat) * 111.0;
            double erroLonKm = (alvo[1] - exibLon) * 111.0
                    * Math.max(0.2, Math.cos(Math.toRadians(exibLat)));
            double erroKm = Math.hypot(erroLatKm, erroLonKm);
            if (erroKm > 25) {
                exibLat = alvo[0]; exibLon = alvo[1];
            } else if (erroKm > 0.001) {
                double tau = erroKm > 3 ? 1.2 : 2.2;
                double alpha = 1 - Math.exp(-dt / tau);
                exibLat += (alvo[0] - exibLat) * alpha;
                exibLon += (alvo[1] - exibLon) * alpha;
            }
            return new double[]{exibLat, exibLon};
        }
    }

    static class Aeroporto {
        String nome = "", cidade = "", iata = "", icao = "", pais = "", paisIso = "";
        double lat = Double.NaN, lon = Double.NaN;
    }

    static class CandidatoRota {
        final List<Aeroporto> aeroportos = new ArrayList<>();
        String fonte = "";
    }

    static class RotaCache {
        final List<CandidatoRota> candidatos = new ArrayList<>();
        int estadoSemRota = ROTA_NAO_ACHADA;
        long expiraEm = 0;
    }

    static class RespostaHttp {
        int codigo;
        String corpo = "";
    }

    final List<Aviao> avioes = new ArrayList<>();
    double centroLat = Double.NaN, centroLon = Double.NaN;
    String centroNome = "minha posição";
    boolean temPosicao = false;
    boolean aguardandoPosicao = false;
    LocationListener ouvintePosicao = null;
    int raioKm = 50;
    boolean pausado = false, buscando = false, exemplo = false;
    // Troca de raio/centro durante uma busca: o resultado velho é
    // descartado (geração) e uma busca nova fica pendente, em vez de
    // mostrar avião do raio antigo fora do círculo até o próximo ciclo.
    boolean buscaPendente = false;
    int geracaoBusca = 0;
    // Última busca BOA: é ela que manda no horário/fonte do status.
    // Busca falha nunca avança esse horário nem finge dado novo.
    long ultimaBuscaBoaEm = 0;
    String fonteUltimaBoa = "—";
    int raioUltimaBoa = -1;
    // Falha de fonte gratuita: espera crescente e nova tentativa sozinho,
    // sem martelar. Cada fonte tem sua própria pausa após falhar; a
    // tentativa seguinte alterna para a outra quando ela estiver livre.
    int falhasSeguidas = 0;
    long proximaTentativaEm = 0;
    long ultimaTentativaEm = 0;
    final long[] fonteFalhouEm = new long[3];
    int proximaFonte = FONTE_OPENSKY; // rotação: próxima a tentar primeiro
    volatile long ultimaChamadaAdsbFiEm = 0; // adsb.fi: no máximo 1 pedido/s
    String ultimoErro = "";
    Aviao selecionado = null;

    // “Girar comigo” (ligado ao abrir na primeira vez): a bússola gira o
    // mapa junto com o corpo, então avião na frente aparece em cima.
    // Desligado no botão, o mapa fica com o Norte pra cima. Só a escolha
    // ligado/desligado fica salva no aparelho; direção e posição, nunca.
    static final String PREFS = "kevin-aviao";
    static final String PREF_GIRAR_COMIGO = "girar_comigo";
    SensorManager sensorManager = null;
    Sensor sensorRotacao = null, sensorMagnetico = null, sensorAcelerometro = null;
    boolean girarComigo = false, bussolaRegistrada = false, temAzimute = false;
    double azimuteSuave = 0; // direção pra onde a pessoa está virada, em graus
    float[] valoresGravidade = null, valoresGeomagneticos = null;
    final SensorEventListener ouvinteBussola = new SensorEventListener() {
        public void onSensorChanged(SensorEvent e) {
            if (!girarComigo) return;
            float[] matriz = new float[9];
            boolean ok = false;
            if (e.sensor.getType() == Sensor.TYPE_ROTATION_VECTOR) {
                SensorManager.getRotationMatrixFromVector(matriz, e.values);
                ok = true;
            } else if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                valoresGravidade = e.values.clone();
            } else if (e.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
                valoresGeomagneticos = e.values.clone();
            }
            if (!ok && valoresGravidade != null && valoresGeomagneticos != null) {
                ok = SensorManager.getRotationMatrix(
                        matriz, null, valoresGravidade, valoresGeomagneticos);
            }
            if (ok) atualizarAzimute(azimuteDaMatriz(matriz));
        }
        public void onAccuracyChanged(Sensor sensor, int precisao) {}
    };

    TextView status, detalhe, listaTitulo;
    LinearLayout lista;
    final Map<String, TextView> cartoesLista = new HashMap<>();
    TextView cartaoVazio = null;
    int tiquesLista = 0;
    MapaView mapa;
    Button btnPausar, btnBuscarVoo, btnGirar;
    final Handler handler = new Handler(Looper.getMainLooper());
    final ExecutorService exec = Executors.newSingleThreadExecutor();
    final ExecutorService rotaExec = Executors.newFixedThreadPool(3);
    final ConcurrentHashMap<String, RotaCache> cacheRotas = new ConcurrentHashMap<>();
    final Set<String> rotasEmConsulta =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    final Runnable tiqueDetalhe = new Runnable() {
        public void run() {
            if (!pausado && temPosicao) {
                // Contagem, lista e mapa contam a mesma história: quem
                // saiu do raio andando entre buscas sai da lista também,
                // em vez de continuar contado mas invisível no mapa.
                if (sincronizarAvioesComRaio()) {
                    desenharLista();
                    atualizarStatus();
                    mostrarDetalhe();
                    mapa.invalidate();
                } else if (selecionado != null) mostrarDetalhe();
                // Distância da lista acompanha o movimento uma vez por
                // segundo, só trocando o texto dos cartões que já existem.
                if (++tiquesLista >= 4) { tiquesLista = 0; atualizarTextosLista(); }
            }
            handler.postDelayed(this, 250);
        }
    };
    final Runnable ciclo = new Runnable() {
        public void run() {
            if (!pausado && !exemplo && temPosicao) buscar();
            handler.postDelayed(this, CICLO_BUSCA_MS);
        }
    };
    // Nova tentativa após falha, na hora marcada pela espera crescente.
    final Runnable tentativaAutomatica = new Runnable() {
        public void run() {
            if (!pausado && !exemplo && temPosicao) buscarInterno(BUSCA_RETRY);
        }
    };
    // Pedidos agrupados (troca rápida de raio / trava curta entre
    // tentativas): só o último raio pedido é buscado, uma vez só.
    final Runnable buscaAgrupada = new Runnable() {
        public void run() {
            if (!pausado && !exemplo && temPosicao) buscarInterno(BUSCA_FORCAR);
        }
    };

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    TextView texto(String s, int sp, int cor, boolean negrito) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(cor);
        if (negrito) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }
    Button botao(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s); b.setAllCaps(false); b.setTextSize(14);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor("#1D4ED8"));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(p);
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        return b;
    }
    void setTextoSeMudou(TextView t, String s) {
        if (t != null && !s.equals(t.getText().toString())) t.setText(s);
    }
    LinearLayout linha() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Sem escolha salva, abre girando (mais intuitivo pra caçar o
        // avião). Com escolha salva, respeita a última da pessoa.
        girarComigo = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(PREF_GIRAR_COMIGO, true);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#081426"));
        LinearLayout raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);
        raiz.setPadding(dp(14), dp(18), dp(14), dp(18));
        scroll.addView(raiz);

        raiz.addView(texto("✈️ Kevin Avião", 26, Color.WHITE, true));
        raiz.addView(texto("Aviões ao vivo perto de você — de onde saiu e pra onde vai", 15, Color.parseColor("#93C5FD"), false));

        status = texto("Toque em 📍 Minha posição para começar a ver os aviões perto de você.", 14, Color.parseColor("#E2E8F0"), false);
        status.setPadding(0, dp(10), 0, dp(4));
        status.setMinLines(3); // altura fixa: atualizar não empurra o painel
        raiz.addView(status);

        LinearLayout l1 = linha();
        l1.addView(botao("🔄 Atualizar", v -> { exemplo = false; if (temPosicao) buscarInterno(BUSCA_MANUAL); else minhaPosicao(); }));
        btnPausar = botao("⏸ Pausar", v -> {
            pausado = !pausado;
            Aviao.movimentoPausado = pausado;
            btnPausar.setText(pausado ? "▶ Continuar" : "⏸ Pausar");
            atualizarStatus();
            mapa.invalidate();
        });
        l1.addView(btnPausar);
        l1.addView(botao("📤 Compartilhar", v -> compartilhar()));
        raiz.addView(l1);

        raiz.addView(texto("Raio de busca:", 14, Color.parseColor("#93C5FD"), true));
        LinearLayout l2 = linha();
        for (int r : new int[]{25, 50, 100, 150}) {
            final int rr = r;
            l2.addView(botao(r + " km", v -> trocarRaio(rr)));
        }
        raiz.addView(l2);

        LinearLayout l3 = linha();
        l3.addView(botao("📍 Minha posição", v -> minhaPosicao()));
        btnGirar = botao("🧭 Girar comigo: desligado", v -> alternarGirarComigo());
        atualizarBotaoGirar();
        l3.addView(btnGirar);
        raiz.addView(l3);

        mapa = new MapaView();
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(340));
        mp.setMargins(0, dp(10), 0, dp(6));
        mapa.setLayoutParams(mp);
        raiz.addView(mapa);
        raiz.addView(texto("Toque num avião do mapa ou da lista pra ver os detalhes; toque de novo no mesmo avião pra desmarcar. O triângulo aponta pra onde ele está voando. Com “Girar comigo” ligado, vire o corpo: avião na sua frente aparece em cima do mapa.",
                12, Color.parseColor("#94A3B8"), false));

        detalhe = texto("", 15, Color.parseColor("#FEF9C3"), false);
        detalhe.setPadding(0, dp(10), 0, dp(4));
        detalhe.setMinLines(7); // altura reservada: detalhe não faz a tela pular
        raiz.addView(detalhe);

        LinearLayout linhaBuscar = linha();
        btnBuscarVoo = botao("🔎 Buscar voo na internet", v -> buscarVooNaInternet());
        btnBuscarVoo.setVisibility(View.INVISIBLE); // reserva o espaço, sem empurrar a lista
        linhaBuscar.addView(btnBuscarVoo);
        raiz.addView(linhaBuscar);

        listaTitulo = texto("Aviões por perto", 18, Color.WHITE, true);
        listaTitulo.setPadding(0, dp(8), 0, dp(4));
        raiz.addView(listaTitulo);
        lista = new LinearLayout(this);
        lista.setOrientation(LinearLayout.VERTICAL);
        raiz.addView(lista);

        TextView como = texto("\nComo funciona e limites\n\n"
                + "• Os dados vêm de receptores ADS-B: o próprio avião transmite posição, altura e velocidade, e voluntários captam esse sinal.\n"
                + "• Fontes de aviões ao vivo, públicas e sem chave, em rotação: OpenSky Network (https://opensky-network.org), adsb.lol (https://adsb.lol) e adsb.fi (https://adsb.fi). Se uma não responder ou estiver no limite, o app tenta a próxima sozinho. Dados da adsb.fi para uso pessoal, sem fins comerciais, com crédito à adsb.fi.\n"
                + "• O avião não transmite origem nem destino. O “saiu de / indo pra” vem de tabela pública pelo número do voo (VRS standing data via adsb.lol; se não tiver, adsbdb), sem chave. É rota provável pelo número do voo.\n"
                + "• Se a fonte pública não tiver a rota, toque num avião e use “Buscar voo na internet”. A busca só abre quando você toca e leva só o número do voo ou a matrícula, sem sua localização.\n"
                + "• Busca dado novo a cada 10 segundos, revezando as três fontes (cada uma só é chamada a cada 30 segundos, pra não estourar o limite gratuito, ainda mais em rede com IP compartilhado). Se a fonte falhar, o app avisa, mantém o último dado bom com o horário dele e tenta de novo sozinho esperando cada vez mais um pouco, alternando a fonte; falha de busca nunca é mostrada como “nenhum avião”. Entre uma busca e outra, o avião anda continuamente no mapa pela velocidade e pelo rumo que ele transmitiu — é estimativa, e quando o dado novo chega a posição desliza até a correção, sem pular. Precisa de internet.\n"
                + "• Nem todo avião aparece: avião pequeno, helicóptero ou quem está sem transmissor pode não entrar. Pode ter alguns segundos de atraso.\n"
                + "• Altura e velocidade são as que o avião transmite; distância é calculada a partir do centro do mapa.\n"
                + "• Nada aparece até você tocar em “Minha posição”. Aí o app pede sua localização e mostra os aviões perto de você. Ela não fica salva; só o centro da busca é enviado à fonte de dados, igual a qualquer mapa. Sem permissão ou sem GPS, ele não inventa uma cidade: pede a localização de novo.\n"
                + "• “Girar comigo” começa ligado, pra avião na sua frente aparecer em cima do mapa. Se preferir o mapa parado com o Norte pra cima, toque no botão pra desligar; o app lembra da sua última escolha. A bússola é usada só para girar o mapa junto com você: essa direção não é salva nem enviada, só a escolha ligado/desligado fica guardada no aparelho. Sem bússola no aparelho, ele avisa e o mapa continua com o Norte pra cima.\n"
                + "• É pra curiosidade. Não serve pra navegação nem segurança de voo.",
                13, Color.parseColor("#CBD5E1"), false);
        raiz.addView(como);
        raiz.addView(texto("\nKevin Avião", 12, Color.parseColor("#64748B"), false));

        setContentView(scroll);
        // Abre girando (padrão ou última escolha). Sem bússola, avisa em
        // português simples e mantém o Norte pra cima, sem travar.
        if (girarComigo) ligarGirarComigo(false);
        atualizarBotaoGirar();
        desenharLista();
        mapa.invalidate();
        pedirLocalizacao("Toque em 📍 Minha posição para começar a ver os aviões perto de você.");
        handler.postDelayed(ciclo, CICLO_BUSCA_MS);
        handler.postDelayed(tiqueDetalhe, 250);
    }

    @Override protected void onPause() {
        super.onPause();
        desregistrarBussola();
        Aviao.movimentoPausado = true;
        handler.removeCallbacks(ciclo); // sem buscar dado com o app escondido
        handler.removeCallbacks(tiqueDetalhe);
        handler.removeCallbacks(tentativaAutomatica);
        handler.removeCallbacks(buscaAgrupada);
    }
    @Override protected void onResume() {
        super.onResume();
        if (girarComigo) registrarBussola();
        Aviao.movimentoPausado = pausado;
        handler.removeCallbacks(ciclo);
        handler.removeCallbacks(tiqueDetalhe);
        handler.postDelayed(ciclo, CICLO_BUSCA_MS);
        handler.postDelayed(tiqueDetalhe, 250);
        if (temPosicao && !pausado && !exemplo) {
            if (falhasSeguidas > 0) reagendarTentativa();
            else buscar();
        }
        if (mapa != null) mapa.invalidate();
    }
    @Override protected void onDestroy() {
        desregistrarBussola();
        handler.removeCallbacks(ciclo);
        handler.removeCallbacks(tiqueDetalhe);
        handler.removeCallbacks(tentativaAutomatica);
        handler.removeCallbacks(buscaAgrupada);
        exec.shutdownNow();
        rotaExec.shutdownNow();
        super.onDestroy();
    }

    boolean prepararBussola() {
        if (sensorManager == null)
            sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensorManager == null) return false;
        if (sensorRotacao == null)
            sensorRotacao = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (sensorRotacao != null) return true;
        if (sensorMagnetico == null)
            sensorMagnetico = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        if (sensorAcelerometro == null)
            sensorAcelerometro = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        return sensorMagnetico != null && sensorAcelerometro != null;
    }
    void registrarBussola() {
        if (bussolaRegistrada || !prepararBussola()) return;
        boolean registrou = false;
        if (sensorRotacao != null) {
            registrou = sensorManager.registerListener(
                    ouvinteBussola, sensorRotacao, SensorManager.SENSOR_DELAY_UI);
        } else {
            boolean mag = sensorManager.registerListener(
                    ouvinteBussola, sensorMagnetico, SensorManager.SENSOR_DELAY_UI);
            boolean acc = sensorManager.registerListener(
                    ouvinteBussola, sensorAcelerometro, SensorManager.SENSOR_DELAY_UI);
            registrou = mag && acc;
            if (!registrou) sensorManager.unregisterListener(ouvinteBussola);
        }
        bussolaRegistrada = registrou;
    }
    void desregistrarBussola() {
        if (sensorManager != null && bussolaRegistrada)
            sensorManager.unregisterListener(ouvinteBussola);
        bussolaRegistrada = false;
    }
    void atualizarBotaoGirar() {
        if (btnGirar == null) return;
        btnGirar.setText(girarComigo ? "🧭 Girar comigo: ligado" : "🧭 Girar comigo: desligado");
        btnGirar.setBackgroundColor(Color.parseColor(girarComigo ? "#047857" : "#1D4ED8"));
        btnGirar.setContentDescription(girarComigo
                ? "Girar comigo ligado. Toque para voltar o Norte pra cima."
                : "Girar comigo desligado. Toque para o mapa girar junto com você.");
    }
    void salvarEscolhaGirar() {
        // Só a escolha ligado/desligado, nada de posição nem direção.
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(PREF_GIRAR_COMIGO, girarComigo).apply();
    }
    // Liga o giro de verdade. Sem bússola ou sem conseguir registrar,
    // avisa e volta pro Norte pra cima, sem travar. Retorna se ligou.
    boolean ligarGirarComigo(boolean avisarSucesso) {
        if (!prepararBussola()) {
            girarComigo = false;
            temAzimute = false;
            // Sem bússola no aparelho, guarda desligado pra não avisar
            // de novo a cada abertura.
            salvarEscolhaGirar();
            Toast.makeText(this,
                    "Este aparelho não tem bússola, então o mapa continua com o Norte pra cima.",
                    Toast.LENGTH_LONG).show();
            atualizarBotaoGirar();
            return false;
        }
        girarComigo = true;
        temAzimute = false;
        valoresGravidade = null;
        valoresGeomagneticos = null;
        registrarBussola();
        if (!bussolaRegistrada) {
            girarComigo = false;
            Toast.makeText(this,
                    "Não consegui ligar a bússola agora. O mapa continua com o Norte pra cima.",
                    Toast.LENGTH_LONG).show();
            atualizarBotaoGirar();
            return false;
        }
        if (avisarSucesso) Toast.makeText(this,
                "Girar comigo ligado: vire o corpo e o mapa gira junto. Avião na frente fica em cima.",
                Toast.LENGTH_LONG).show();
        atualizarBotaoGirar();
        return true;
    }
    void alternarGirarComigo() {
        if (!girarComigo) {
            // Só salva a escolha se o giro ligou de verdade.
            if (ligarGirarComigo(true)) salvarEscolhaGirar();
        } else {
            girarComigo = false;
            temAzimute = false;
            desregistrarBussola();
            salvarEscolhaGirar();
            Toast.makeText(this, "Girar comigo desligado: Norte pra cima de novo.",
                    Toast.LENGTH_SHORT).show();
            atualizarBotaoGirar();
        }
        if (mapa != null) mapa.invalidate();
    }
    // Direção pra onde a pessoa está virada, a partir da matriz de rotação.
    // Com o celular mais deitado, manda o topo da tela; com ele mais em pé,
    // manda a direção pra onde a tela está apontando. Misturar os dois pela
    // força horizontal de cada um evita o salto quando a pessoa inclina.
    double azimuteDaMatriz(float[] matrizOriginal) {
        float[] matriz = matrizOriginal;
        try {
            Display tela = getWindowManager().getDefaultDisplay();
            int giroTela = tela == null ? Surface.ROTATION_0 : tela.getRotation();
            int eixoX = SensorManager.AXIS_X, eixoY = SensorManager.AXIS_Y;
            if (giroTela == Surface.ROTATION_90) {
                eixoX = SensorManager.AXIS_Y; eixoY = SensorManager.AXIS_MINUS_X;
            } else if (giroTela == Surface.ROTATION_180) {
                eixoX = SensorManager.AXIS_MINUS_X; eixoY = SensorManager.AXIS_MINUS_Y;
            } else if (giroTela == Surface.ROTATION_270) {
                eixoX = SensorManager.AXIS_MINUS_Y; eixoY = SensorManager.AXIS_X;
            }
            if (giroTela != Surface.ROTATION_0) {
                float[] remapeada = new float[9];
                if (SensorManager.remapCoordinateSystem(matrizOriginal, eixoX, eixoY, remapeada))
                    matriz = remapeada;
            }
        } catch (Exception ignored) {}
        // Colunas da matriz: eixos da tela no mundo (leste, norte, cima).
        double topoLeste = matriz[1], topoNorte = matriz[4];
        double frenteLeste = -matriz[2], frenteNorte = -matriz[5];
        double pesoTopo = topoLeste * topoLeste + topoNorte * topoNorte;
        double pesoFrente = frenteLeste * frenteLeste + frenteNorte * frenteNorte;
        double leste = topoLeste * pesoTopo + frenteLeste * pesoFrente;
        double norte = topoNorte * pesoTopo + frenteNorte * pesoFrente;
        if (Math.hypot(leste, norte) < 0.0001) return azimuteSuave;
        return (Math.toDegrees(Math.atan2(leste, norte)) + 360) % 360;
    }
    void atualizarAzimute(double novo) {
        novo = (novo % 360 + 360) % 360;
        if (!temAzimute) {
            azimuteSuave = novo;
            temAzimute = true;
            if (mapa != null) mapa.invalidate();
            return;
        }
        double diferenca = ((novo - azimuteSuave + 540) % 360) - 180;
        if (Math.abs(diferenca) < 1.0) return; // zona morta: parado não treme
        double alpha = Math.abs(diferenca) > 60 ? 0.45 : 0.22;
        azimuteSuave = (azimuteSuave + diferenca * alpha + 360) % 360;
        if (mapa != null) mapa.invalidate();
    }
    double giroMapaGraus() {
        return girarComigo && temAzimute ? azimuteSuave : 0;
    }

    void pedirLocalizacao(String msg) {
        setTextoSeMudou(status, "📍 " + msg);
        setTextoSeMudou(listaTitulo, "Aviões por perto");
    }
    String horaDe(long ms) {
        return new SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(new Date(ms));
    }
    void atualizarStatus() {
        if (!temPosicao && !exemplo) {
            pedirLocalizacao("Toque em \uD83D\uDCCD Minha posição para começar a ver os aviões perto de você.");
            return;
        }
        sincronizarAvioesComRaio();
        String s;
        if (exemplo) {
            s = "\uD83D\uDC40 Exemplo fictício — toque em Atualizar pra ver ao vivo";
        } else if (ultimaBuscaBoaEm == 0) {
            // Ainda nenhuma busca boa: nada de fingir dado.
            if (buscando) {
                s = "Buscando aviões… (" + centroNome + ", raio " + raioKm + " km)";
            } else if (!ultimoErro.isEmpty()) {
                s = "\u26A0\uFE0F Ainda não consegui buscar os aviões no raio de "
                        + raioKm + " km. Vou tentar de novo sozinho; "
                        + "toque em Atualizar pra tentar já.";
            } else {
                s = "Buscando aviões… (" + centroNome + ", raio " + raioKm + " km)";
            }
        } else {
            boolean raioBuscado = raioKm == raioUltimaBoa;
            s = avioes.size() + (avioes.size() == 1 ? " avião" : " aviões")
                    + (raioBuscado
                        ? " num raio de " + raioKm + " km de " + centroNome
                        : " do último dado bom, do raio de " + raioUltimaBoa
                            + " km de " + centroNome)
                    + "\nÚltima busca boa às " + horaDe(ultimaBuscaBoaEm)
                    + " • Fonte: " + fonteUltimaBoa
                    + (pausado ? " • \u23F8 pausado"
                               : " • dado novo a cada 10 s, movimento ao vivo no mapa");
            if (!ultimoErro.isEmpty()) {
                s += "\n\u26A0\uFE0F Não consegui buscar agora. Mostrando o último "
                        + "dado bom das " + horaDe(ultimaBuscaBoaEm)
                        + " (fonte " + fonteUltimaBoa + ").";
                if (!raioBuscado)
                    s += " Ainda não consegui buscar o raio de " + raioKm + " km.";
                s += " Vou tentar de novo sozinho.";
            } else if (buscando) {
                s += "\nBuscando dado novo…";
            }
            if (avioes.isEmpty() && ultimoErro.isEmpty() && raioBuscado)
                s += "\nNenhum avião transmitindo agora nesse raio. Tente um raio maior.";
        }
        setTextoSeMudou(status, s);
        setTextoSeMudou(listaTitulo, "Aviões por perto (" + avioes.size() + ")");
    }

    // Trocar o raio redesenha o mapa na hora com a escala nova. Sem
    // filtrar, avião do raio antigo aparece fora do círculo até a busca
    // nova voltar — e ela podia nem sair (busca em andamento ou trava
    // de 4 s), só no ciclo de 10 s. Então: filtra já, invalida o
    // resultado em andamento e força a busca do raio novo.
    void trocarRaio(int novoRaio) {
        raioKm = novoRaio;
        exemplo = false;
        geracaoBusca++;
        filtrarForaDoRaio();
        desenharLista();
        mapa.invalidate();
        mostrarDetalhe();
        if (temPosicao) {
            atualizarStatus();
            // Troca rápida de raio não dispara uma busca por toque:
            // espera um instante e busca só o último raio pedido.
            handler.removeCallbacks(buscaAgrupada);
            handler.postDelayed(buscaAgrupada, 800);
        } else {
            pedirLocalizacao("Toque em 📍 Minha posição para começar a ver os aviões perto de você.");
        }
    }

    // Tira da tela quem já está fora do raio atual (pela posição
    // mostrada, que anda entre uma busca e outra). É isto que mantém
    // contagem, lista e mapa iguais: avião fora do círculo não fica
    // contado na lista invisível no mapa. Devolve se algo saiu.
    boolean sincronizarAvioesComRaio() {
        if (!temPosicao) return false;
        boolean mudou = false;
        Iterator<Aviao> it = avioes.iterator();
        while (it.hasNext()) {
            Aviao a = it.next();
            double[] agora = a.latLonAgora();
            if (!Double.isFinite(agora[0]) || !Double.isFinite(agora[1])) {
                it.remove();
                if (a == selecionado) selecionado = null;
                mudou = true;
                continue;
            }
            a.distKm = distanciaKm(centroLat, centroLon, agora[0], agora[1]);
            a.rumoDeMim = rumoGraus(centroLat, centroLon, agora[0], agora[1]);
            if (a.distKm > raioKm) {
                it.remove();
                if (a == selecionado) selecionado = null;
                mudou = true;
            }
        }
        return mudou;
    }
    void filtrarForaDoRaio() { sincronizarAvioesComRaio(); }

    // Se a posição mostrada (estimada/deslizando) ficou fora do raio mas
    // o dado da fonte diz que o avião está dentro, encaixa a exibição no
    // dado real. Sem isto, ele entrava na contagem/lista mas o desenho
    // pulava quem estava fora do círculo: “1 avião” com o mapa vazio.
    void ajustarExibicaoAoRaio(Aviao a) {
        if (!temPosicao) return;
        double[] mostrada = a.latLonAgora();
        double distMostrada = distanciaKm(centroLat, centroLon, mostrada[0], mostrada[1]);
        if (distMostrada <= raioKm) return;
        double[] alvo = a.alvoAgora();
        double distAlvo = distanciaKm(centroLat, centroLon, alvo[0], alvo[1]);
        if (distAlvo <= raioKm) {
            a.exibLat = alvo[0]; a.exibLon = alvo[1];
            a.exibicaoPronta = true;
            a.ultimoQuadroMs = SystemClock.elapsedRealtime();
        } else {
            double distMedida = distanciaKm(centroLat, centroLon, a.lat, a.lon);
            if (distMedida <= raioKm) {
                a.exibLat = a.lat; a.exibLon = a.lon;
                a.exibicaoPronta = true;
                a.ultimoQuadroMs = SystemClock.elapsedRealtime();
            }
        }
    }

    void buscar() { buscarInterno(BUSCA_CICLO); }

    // Espera crescente após falha: 10 s, 20 s, 40 s, 40 s...
    long esperaAposFalhaMs() {
        int exp = Math.min(Math.max(falhasSeguidas - 1, 0), 2);
        return 10000L << exp;
    }
    void reagendarTentativa() {
        handler.removeCallbacks(tentativaAutomatica);
        if (pausado || exemplo || !temPosicao || falhasSeguidas == 0) return;
        long espera = proximaTentativaEm - System.currentTimeMillis();
        if (espera < 0) espera = 0;
        handler.postDelayed(tentativaAutomatica, espera);
    }
    void agendarRetryAposFalha() {
        long agora = System.currentTimeMillis();
        long espera = esperaAposFalhaMs();
        // Não tenta antes de alguma fonte sair da pausa dela, mas também
        // não espera mais que 60 s: a tentativa seguinte alterna a fonte.
        long primeiraLivre = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long livre = fonteFalhouEm[i] == 0 ? agora
                    : fonteFalhouEm[i] + PAUSA_FONTE_MS[i];
            primeiraLivre = Math.min(primeiraLivre, livre);
        }
        if (primeiraLivre > agora)
            espera = Math.max(espera, Math.min(primeiraLivre - agora, 60000));
        proximaTentativaEm = agora + espera;
        reagendarTentativa();
    }

    void buscarInterno(int modo) {
        if (!temPosicao) {
            pedirLocalizacao("Toque em 📍 Minha posição para começar a ver os aviões perto de você.");
            return;
        }
        if (buscando) {
            // Não perde o pedido: quando a busca atual terminar, busca
            // de novo já com o raio/centro novo (só o último pedido).
            if (modo != BUSCA_CICLO) buscaPendente = true;
            return;
        }
        long agoraMs = System.currentTimeMillis();
        if (modo == BUSCA_CICLO || modo == BUSCA_FORCAR) {
            // Em espera após falha, ciclo e troca de raio não martelam a
            // fonte: a tentativa marcada busca o raio atual quando vencer.
            if (falhasSeguidas > 0 && agoraMs < proximaTentativaEm) {
                reagendarTentativa();
                atualizarStatus();
                return;
            }
        }
        if (modo != BUSCA_MANUAL && agoraMs - ultimaTentativaEm < 4000) {
            // Agrupa pedidos colados: uma busca só, com o último raio.
            handler.removeCallbacks(buscaAgrupada);
            handler.postDelayed(buscaAgrupada, 4000 - (agoraMs - ultimaTentativaEm));
            return;
        }
        if (modo == BUSCA_MANUAL) {
            handler.removeCallbacks(tentativaAutomatica);
            handler.removeCallbacks(buscaAgrupada);
        }
        ultimaTentativaEm = agoraMs;
        buscando = true;
        atualizarStatus();
        final double clat = centroLat, clon = centroLon;
        final int raio = raioKm;
        final int geracao = geracaoBusca;
        // Ordem das fontes decidida aqui (thread da tela): começa na
        // próxima da rotação e segue a fila; fonte em pausa após falha
        // é pulada. Manual (Atualizar) tenta as três, na ordem da fila.
        final int fonteInicial = proximaFonte;
        final boolean[] fonteLivre = new boolean[3];
        for (int i = 0; i < 3; i++)
            fonteLivre[i] = modo == BUSCA_MANUAL || fonteFalhouEm[i] == 0
                    || agoraMs - fonteFalhouEm[i] >= PAUSA_FONTE_MS[i];
        exec.execute(() -> {
            List<Aviao> achados = null;
            String f = "";
            boolean[] tentou = new boolean[3];
            boolean[] deuCerto = new boolean[3];
            int fonteBoa = -1;
            for (int vez = 0; vez < 3 && achados == null; vez++) {
                int idx = (fonteInicial + vez) % 3;
                if (!fonteLivre[idx]) continue;
                tentou[idx] = true;
                try {
                    if (idx == FONTE_OPENSKY) achados = buscarOpenSky(clat, clon, raio);
                    else if (idx == FONTE_ADSB_LOL) achados = buscarAdsbLol(clat, clon, raio);
                    else achados = buscarAdsbFi(clat, clon, raio);
                    f = NOME_FONTE[idx];
                    deuCerto[idx] = true;
                    fonteBoa = idx;
                } catch (Exception e) { /* pausa e rotação tratadas na volta */ }
            }
            final List<Aviao> fim = achados;
            final String ff = f;
            final boolean[] tTentou = tentou, tCerto = deuCerto;
            final int tFonteBoa = fonteBoa;
            handler.post(() -> {
                buscando = false;
                long agora = System.currentTimeMillis();
                boolean tentouAlguma = false;
                for (int i = 0; i < 3; i++) {
                    if (tTentou[i]) {
                        tentouAlguma = true;
                        fonteFalhouEm[i] = tCerto[i] ? 0 : agora;
                    }
                }
                // Rotação: deu certo numa fonte, a próxima busca começa
                // na seguinte (espalha o uso e poupa o limite de cada
                // uma). Falhou tudo, a próxima tentativa começa na
                // fonte seguinte à que começou esta.
                if (tFonteBoa >= 0) proximaFonte = (tFonteBoa + 1) % 3;
                else if (tentouAlguma) proximaFonte = (fonteInicial + 1) % 3;
                if (geracao != geracaoBusca) {
                    // Raio ou centro mudou no meio: este resultado é do
                    // raio antigo, não entra na tela. Busca o novo já
                    // (agrupado/respeitando espera, sem martelar).
                    buscaPendente = false;
                    if (fim == null) {
                        falhasSeguidas++;
                        ultimoErro = "falha";
                        agendarRetryAposFalha();
                    }
                    buscarInterno(BUSCA_FORCAR);
                    atualizarStatus();
                    return;
                }
                if (fim != null) {
                    String chaveSel = selecionado != null ? selecionado.chave() : null;
                    List<Aviao> mesclados = mesclarAvioes(fim);
                    avioes.clear(); avioes.addAll(mesclados);
                    sincronizarAvioesComRaio();
                    ultimaBuscaBoaEm = agora;
                    fonteUltimaBoa = ff;
                    raioUltimaBoa = raio;
                    ultimoErro = "";
                    falhasSeguidas = 0;
                    proximaTentativaEm = 0;
                    handler.removeCallbacks(tentativaAutomatica);
                    selecionado = null;
                    if (chaveSel != null)
                        for (Aviao a : avioes)
                            if (a.chave().equals(chaveSel)) { selecionado = a; break; }
                    prepararRotas();
                } else {
                    // Falha nunca vira “zero avião” nem dado novo: mantém
                    // o último dado bom (se houver), marca o erro e agenda
                    // a próxima tentativa sozinho, alternando a fonte.
                    falhasSeguidas++;
                    ultimoErro = "falha";
                    agendarRetryAposFalha();
                }
                desenharLista();
                mapa.invalidate();
                atualizarStatus();
                mostrarDetalhe();
                if (buscaPendente) {
                    buscaPendente = false;
                    buscarInterno(BUSCA_FORCAR);
                }
            });
        });
    }

    // Junta o dado novo com o que já estava na tela: mesmo avião mantém a
    // posição mostrada (desliza até a correção, sem pular), a rota já
    // achada e o lugar na lista. Só entra/sai quem realmente entrou/saiu.
    List<Aviao> mesclarAvioes(List<Aviao> novos) {
        long agora = System.currentTimeMillis();
        Map<String, Aviao> porChave = new HashMap<>();
        for (Aviao a : novos) porChave.putIfAbsent(a.chave(), a);
        List<Aviao> out = new ArrayList<>();
        for (Aviao antigo : avioes) {
            Aviao novo = porChave.remove(antigo.chave());
            if (novo == null) {
                // Esta fonte não viu o avião, mas outra pode ter visto:
                // ele continua no radar (andando pela última velocidade
                // e rumo) até a tolerância vencer. É isto que acaba com
                // o some-e-volta a cada troca de fonte. Quem saiu do
                // raio andando sai já, em sincronizarAvioesComRaio().
                if (antigo.vistoEmMs > 0
                        && agora - antigo.vistoEmMs <= TOLERANCIA_AUSENCIA_MS)
                    out.add(antigo);
                continue;
            }
            novo.vistoEmMs = agora;
            protegerRumoAbsurdo(antigo, novo);
            novo.copiarExibicaoDe(antigo);
            ajustarExibicaoAoRaio(novo);
            if (novo.registro.isEmpty()) novo.registro = antigo.registro;
            if (novo.tipo.isEmpty()) novo.tipo = antigo.tipo;
            if (novo.paisOrigem.isEmpty()) novo.paisOrigem = antigo.paisOrigem;
            if (novo.voo.equals(antigo.voo)) {
                novo.rotaTexto = antigo.rotaTexto;
                novo.rotaDetalhe = antigo.rotaDetalhe;
                novo.rotaEstado = antigo.rotaEstado;
                novo.rotaIncompativel = antigo.rotaIncompativel;
            }
            out.add(novo);
        }
        List<Aviao> restantes = new ArrayList<>(porChave.values());
        ordenar(restantes);
        for (Aviao novo : restantes) {
            novo.vistoEmMs = agora;
            novo.prepararExibicao();
            ajustarExibicaoAoRaio(novo);
            out.add(novo);
        }
        return out;
    }

    // Avião "andando de ré": de vez em quando uma fonte manda um rumo
    // momentâneo absurdo (quase oposto ao de verdade) e o desenho girava
    // e andava pra trás até a próxima busca. Se o rumo novo virou mais
    // de 120 graus de uma vez, com o avião rápido e no ar, e o caminho
    // entre a posição anterior e a nova combina com o rumo antigo (ou
    // seja, ele continuou indo pra onde ia), o rumo novo é ignorado
    // neste ciclo. Se o rumo "absurdo" repetir na busca seguinte, aí é
    // curva de verdade e ele é aceito. Rumo em velocidade muito baixa
    // também é pouco confiável: mantém o anterior.
    void protegerRumoAbsurdo(Aviao antigo, Aviao novo) {
        if (novo.rumo < 0) { novo.rumo = antigo.rumo; return; }
        if (antigo.rumo < 0) return;
        if (!novo.solo && novo.velKmh >= 0 && novo.velKmh < 60
                && antigo.velKmh >= 60) {
            novo.rumo = antigo.rumo;
            return;
        }
        double dif = Math.abs(((novo.rumo - antigo.rumo + 540) % 360) - 180);
        if (dif <= 120 || novo.solo || novo.velKmh < 150) {
            novo.rumosSuspeitos = 0;
            return;
        }
        // Para onde ele realmente se deslocou desde a última posição?
        double deslocKm = distanciaKm(antigo.lat, antigo.lon, novo.lat, novo.lon);
        boolean caminhoCombinaComAntigo = true;
        if (deslocKm > 0.3) {
            double rumoDesloc = rumoGraus(antigo.lat, antigo.lon, novo.lat, novo.lon);
            double difDesloc = Math.abs(((rumoDesloc - antigo.rumo + 540) % 360) - 180);
            caminhoCombinaComAntigo = difDesloc <= 60;
        }
        if (caminhoCombinaComAntigo && antigo.rumosSuspeitos == 0) {
            novo.rumosSuspeitos = 1;
            novo.rumo = antigo.rumo; // ignora o rumo absurdo neste ciclo
        } else {
            novo.rumosSuspeitos = 0; // repetiu ou o caminho confirma: é real
        }
    }

    RespostaHttp baixarResposta(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("User-Agent", "KevinAviao/2.7 (Android)");
        c.setRequestProperty("Accept", "application/json");
        RespostaHttp resp = new RespostaHttp();
        try {
            resp.codigo = c.getResponseCode();
            InputStream in = resp.codigo >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String linha;
                    while ((linha = r.readLine()) != null) sb.append(linha);
                }
                resp.corpo = sb.toString();
            }
        } finally { c.disconnect(); }
        return resp;
    }

    String baixar(String url, int timeoutMs) throws Exception {
        RespostaHttp resp = baixarResposta(url, timeoutMs);
        if (resp.codigo != 200) throw new Exception("HTTP " + resp.codigo);
        return resp.corpo;
    }

    List<Aviao> buscarOpenSky(double clat, double clon, int raio) throws Exception {
        double dLat = raio / 111.0;
        double dLon = raio / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(clat))));
        String url = String.format(Locale.US,
                "https://opensky-network.org/api/states/all?lamin=%.4f&lomin=%.4f&lamax=%.4f&lomax=%.4f",
                clat - dLat, clon - dLon, clat + dLat, clon + dLon);
        JSONObject j = new JSONObject(baixar(url, 7000));
        JSONArray estados = j.optJSONArray("states");
        List<Aviao> out = new ArrayList<>();
        if (estados == null) return out;
        for (int i = 0; i < estados.length(); i++) {
            JSONArray s = estados.optJSONArray(i);
            if (s == null || s.isNull(5) || s.isNull(6)) continue;
            Aviao a = new Aviao();
            a.id = s.optString(0, "").trim().toLowerCase(Locale.ROOT);
            a.voo = s.optString(1, "").trim().toUpperCase(Locale.ROOT);
            a.callsignReal = !a.voo.isEmpty();
            if (a.voo.isEmpty()) a.voo = s.optString(0, "sem nome").toUpperCase(Locale.ROOT);
            a.paisOrigem = s.optString(2, "");
            a.lon = s.optDouble(5); a.lat = s.optDouble(6);
            a.solo = s.optBoolean(8, false);
            if (!s.isNull(7)) a.altM = s.optDouble(7);
            else if (!s.isNull(13)) a.altM = s.optDouble(13);
            if (!s.isNull(9)) a.velKmh = s.optDouble(9) * 3.6;
            if (!s.isNull(10)) a.rumo = s.optDouble(10);
            a.posEmMs = !s.isNull(3) ? (long) (s.optDouble(3) * 1000)
                    : System.currentTimeMillis();
            completar(a, clat, clon);
            if (a.distKm <= raio) out.add(a);
        }
        ordenar(out);
        return out;
    }

    List<Aviao> buscarAdsbLol(double clat, double clon, int raio) throws Exception {
        int nm = (int) Math.ceil(raio / 1.852);
        String url = String.format(Locale.US, "https://api.adsb.lol/v2/point/%.4f/%.4f/%d", clat, clon, nm);
        return buscarFormatoAc(url, clat, clon, raio);
    }

    // adsb.fi open data (terceira fonte, sem chave): endpoint público v3,
    // raio em milhas náuticas até 250 NM, formato compatível com
    // ADS-B Exchange v2 (ac[] igual ao da adsb.lol). Limite público de
    // 1 pedido por segundo, uso pessoal e não comercial, com crédito à
    // adsb.fi (https://adsb.fi) nos créditos do app.
    List<Aviao> buscarAdsbFi(double clat, double clon, int raio) throws Exception {
        long esperaMs = 1100 - (System.currentTimeMillis() - ultimaChamadaAdsbFiEm);
        if (esperaMs > 0) Thread.sleep(esperaMs);
        ultimaChamadaAdsbFiEm = System.currentTimeMillis();
        int nm = Math.min(250, (int) Math.ceil(raio / 1.852));
        String url = String.format(Locale.US,
                "https://opendata.adsb.fi/api/v3/lat/%.4f/lon/%.4f/dist/%d",
                clat, clon, nm);
        return buscarFormatoAc(url, clat, clon, raio);
    }

    // Parser comum das fontes no formato ac[] (adsb.lol e adsb.fi):
    // distância/rumo calculados aqui, filtro pelo raio e ordem por
    // distância, igual nas duas.
    List<Aviao> buscarFormatoAc(String url, double clat, double clon, int raio) throws Exception {
        JSONObject j = new JSONObject(baixar(url, 12000));
        long agoraFonte = j.optLong("now", System.currentTimeMillis());
        JSONArray ac = j.optJSONArray("ac");
        List<Aviao> out = new ArrayList<>();
        if (ac == null) return out;
        for (int i = 0; i < ac.length(); i++) {
            JSONObject o = ac.optJSONObject(i);
            if (o == null || !o.has("lat") || !o.has("lon")) continue;
            Aviao a = new Aviao();
            a.id = o.optString("hex", "").trim().toLowerCase(Locale.ROOT);
            a.voo = o.optString("flight", "").trim().toUpperCase(Locale.ROOT);
            a.callsignReal = !a.voo.isEmpty();
            a.registro = o.optString("r", "").trim();
            a.tipo = o.optString("t", "").trim();
            if (a.voo.isEmpty()) a.voo = !a.registro.isEmpty() ? a.registro : "sem nome";
            a.lat = o.optDouble("lat"); a.lon = o.optDouble("lon");
            Object alt = o.opt("alt_baro");
            if (alt instanceof Number) a.altM = ((Number) alt).doubleValue() * 0.3048;
            else if ("ground".equals(String.valueOf(alt))) { a.solo = true; a.altM = 0; }
            if (o.has("gs")) a.velKmh = o.optDouble("gs") * 1.852;
            if (o.has("track")) a.rumo = o.optDouble("track");
            a.posEmMs = agoraFonte - (long) (o.optDouble("seen_pos", 0) * 1000);
            completar(a, clat, clon);
            if (a.distKm <= raio) out.add(a);
        }
        ordenar(out);
        return out;
    }

    void completar(Aviao a, double clat, double clon) {
        a.distKm = distanciaKm(clat, clon, a.lat, a.lon);
        a.rumoDeMim = rumoGraus(clat, clon, a.lat, a.lon);
    }
    void ordenar(List<Aviao> l) {
        Collections.sort(l, (x, y) -> Double.compare(x.distKm, y.distKm));
    }

    boolean vooElegivelParaRota(Aviao a) {
        return a != null && a.callsignReal
                && a.voo.matches("^[A-Z]{3}[0-9][0-9A-Z]{0,4}$");
    }

    void prepararRotas() {
        if (exemplo) return;
        List<Aviao> ordem = new ArrayList<>(avioes);
        if (selecionado != null && ordem.remove(selecionado)) ordem.add(0, selecionado);
        int novasConsultas = 0;
        long agora = System.currentTimeMillis();
        for (Aviao a : ordem) {
            if (!vooElegivelParaRota(a)) continue;
            RotaCache cache = cacheRotas.get(a.voo);
            if (cache != null && agora < cache.expiraEm) {
                aplicarRota(a, cache);
                continue;
            }
            if (rotasEmConsulta.contains(a.voo)) {
                if (a.rotaEstado != ROTA_ACHADA) a.rotaEstado = ROTA_PROCURANDO;
                continue;
            }
            if (a == selecionado || novasConsultas < 15) {
                if (consultarRota(a)) novasConsultas++;
            }
        }
    }

    boolean consultarRota(Aviao a) {
        if (!vooElegivelParaRota(a) || !rotasEmConsulta.add(a.voo)) return false;
        if (a.rotaEstado != ROTA_ACHADA) a.rotaEstado = ROTA_PROCURANDO;
        final String voo = a.voo;
        final double lat = a.lat, lon = a.lon, rumo = a.rumo;
        final boolean solo = a.solo;
        try {
            rotaExec.execute(() -> {
                RotaCache resultado;
                try {
                    resultado = buscarRota(voo, lat, lon, rumo, solo);
                } catch (Exception e) {
                    resultado = new RotaCache();
                    resultado.estadoSemRota = ROTA_ERRO;
                    resultado.expiraEm = System.currentTimeMillis() + 5 * 60 * 1000L;
                }
                cacheRotas.put(voo, resultado);
                rotasEmConsulta.remove(voo);
                final RotaCache fim = resultado;
                handler.post(() -> {
                    boolean mudou = false;
                    for (Aviao atual : avioes) {
                        if (voo.equals(atual.voo)) {
                            String antes = atual.rotaEstado + "|" + atual.rotaTexto;
                            aplicarRota(atual, fim);
                            String depois = atual.rotaEstado + "|" + atual.rotaTexto;
                            if (!antes.equals(depois)) mudou = true;
                        }
                    }
                    if (mudou && !exemplo) {
                        desenharLista();
                        mostrarDetalhe();
                    }
                });
            });
            return true;
        } catch (RejectedExecutionException e) {
            rotasEmConsulta.remove(voo);
            return false;
        }
    }

    RotaCache buscarRota(String voo, double lat, double lon, double rumo, boolean solo) {
        RotaCache resultado = new RotaCache();
        boolean houveErro = false;

        try {
            CandidatoRota vrs = buscarRotaVrs(voo);
            if (vrs != null) {
                resultado.candidatos.add(vrs);
                if (rotaCombina(vrs, lat, lon, rumo, solo)) {
                    if (faltaPaisOuNomeAeroporto(vrs)) {
                        try {
                            CandidatoRota complemento = buscarRotaAdsbdb(voo);
                            if (complemento != null) completarDadosAeroportos(vrs, complemento);
                        } catch (Exception ignored) {
                            // A rota VRS continua válida mesmo sem o complemento.
                        }
                    }
                    resultado.expiraEm = System.currentTimeMillis() + 2 * 60 * 60 * 1000L;
                    return resultado;
                }
            }
        } catch (Exception e) {
            houveErro = true;
        }

        try {
            CandidatoRota adsbdb = buscarRotaAdsbdb(voo);
            if (adsbdb != null) resultado.candidatos.add(adsbdb);
        } catch (Exception e) {
            houveErro = true;
        }

        if (!resultado.candidatos.isEmpty()) {
            resultado.expiraEm = System.currentTimeMillis() + 2 * 60 * 60 * 1000L;
        } else if (houveErro) {
            resultado.estadoSemRota = ROTA_ERRO;
            resultado.expiraEm = System.currentTimeMillis() + 5 * 60 * 1000L;
        } else {
            resultado.estadoSemRota = ROTA_NAO_ACHADA;
            resultado.expiraEm = System.currentTimeMillis() + 20 * 60 * 1000L;
        }
        return resultado;
    }

    CandidatoRota buscarRotaVrs(String voo) throws Exception {
        String prefixo = voo.substring(0, 2);
        String url = "https://vrs-standing-data.adsb.lol/routes/" + prefixo + "/" + voo + ".json";
        RespostaHttp resp = baixarResposta(url, 6000);
        if (resp.codigo == 404) return null;
        if (resp.codigo != 200) throw new Exception("HTTP " + resp.codigo);
        JSONObject j = new JSONObject(resp.corpo);
        CandidatoRota candidato = new CandidatoRota();
        candidato.fonte = "VRS standing data via adsb.lol";
        JSONArray aeroportos = j.optJSONArray("_airports");
        if (aeroportos != null) {
            for (int i = 0; i < aeroportos.length(); i++) {
                JSONObject o = aeroportos.optJSONObject(i);
                if (o == null) continue;
                Aeroporto ap = new Aeroporto();
                ap.nome = primeiroTexto(o, "name", "airport_name", "airportName");
                ap.cidade = primeiroTexto(o, "location", "municipality", "city");
                ap.iata = o.optString("iata", "").trim().toUpperCase(Locale.ROOT);
                ap.icao = o.optString("icao", "").trim().toUpperCase(Locale.ROOT);
                preencherPais(ap, o);
                if (o.has("lat")) ap.lat = o.optDouble("lat", Double.NaN);
                if (o.has("lon")) ap.lon = o.optDouble("lon", Double.NaN);
                if (!ap.nome.isEmpty() || !ap.cidade.isEmpty() || !ap.iata.isEmpty() || !ap.icao.isEmpty())
                    candidato.aeroportos.add(ap);
            }
        }
        if (candidato.aeroportos.size() < 2) {
            candidato.aeroportos.clear();
            String codigos = j.optString("_airport_codes_iata", "").trim();
            if (codigos.isEmpty()) codigos = j.optString("airport_codes", "").trim();
            if (!codigos.isEmpty()) {
                for (String codigo : codigos.split("-")) {
                    String c = codigo.trim().toUpperCase(Locale.ROOT);
                    if (c.isEmpty()) continue;
                    Aeroporto ap = new Aeroporto();
                    ap.nome = c;
                    if (c.length() == 3) ap.iata = c; else ap.icao = c;
                    candidato.aeroportos.add(ap);
                }
            }
        }
        return candidato.aeroportos.size() >= 2 ? candidato : null;
    }

    CandidatoRota buscarRotaAdsbdb(String voo) throws Exception {
        String url = "https://api.adsbdb.com/v0/callsign/" + voo;
        RespostaHttp resp = baixarResposta(url, 6000);
        if (resp.codigo == 404) return null;
        if (resp.codigo != 200) throw new Exception("HTTP " + resp.codigo);
        JSONObject j = new JSONObject(resp.corpo);
        JSONObject resposta = j.optJSONObject("response");
        if (resposta == null) return null;
        JSONObject rota = resposta.optJSONObject("flightroute");
        if (rota == null) return null;
        CandidatoRota candidato = new CandidatoRota();
        candidato.fonte = "adsbdb";
        adicionarAeroportoAdsbdb(candidato, rota.optJSONObject("origin"));
        Object meio = rota.opt("midpoint");
        if (meio instanceof JSONObject) {
            adicionarAeroportoAdsbdb(candidato, (JSONObject) meio);
        } else if (meio instanceof JSONArray) {
            JSONArray meios = (JSONArray) meio;
            for (int i = 0; i < meios.length(); i++)
                adicionarAeroportoAdsbdb(candidato, meios.optJSONObject(i));
        }
        adicionarAeroportoAdsbdb(candidato, rota.optJSONObject("destination"));
        return candidato.aeroportos.size() >= 2 ? candidato : null;
    }

    void adicionarAeroportoAdsbdb(CandidatoRota candidato, JSONObject o) {
        if (o == null) return;
        Aeroporto ap = new Aeroporto();
        ap.nome = primeiroTexto(o, "name", "airport_name", "airportName");
        ap.cidade = primeiroTexto(o, "municipality", "location", "city");
        ap.iata = o.optString("iata_code", o.optString("iata", "")).trim().toUpperCase(Locale.ROOT);
        ap.icao = o.optString("icao_code", o.optString("icao", "")).trim().toUpperCase(Locale.ROOT);
        preencherPais(ap, o);
        if (o.has("latitude")) ap.lat = o.optDouble("latitude", Double.NaN);
        else if (o.has("lat")) ap.lat = o.optDouble("lat", Double.NaN);
        if (o.has("longitude")) ap.lon = o.optDouble("longitude", Double.NaN);
        else if (o.has("lon")) ap.lon = o.optDouble("lon", Double.NaN);
        if (!ap.nome.isEmpty() || !ap.cidade.isEmpty() || !ap.iata.isEmpty() || !ap.icao.isEmpty())
            candidato.aeroportos.add(ap);
    }


    void preencherPais(Aeroporto ap, JSONObject o) {
        ap.pais = primeiroTexto(o, "country_name", "country", "countryName");
        ap.paisIso = primeiroTexto(o, "country_iso_name", "country_iso2", "country_iso",
                "country_code", "countryIso", "iso_country").toUpperCase(Locale.ROOT);
        // Alguns registros trazem o código ISO no próprio campo country.
        if (ap.paisIso.isEmpty() && ap.pais.length() == 2) {
            ap.paisIso = ap.pais.toUpperCase(Locale.ROOT);
            ap.pais = "";
        }
        if (ap.paisIso.length() != 2) ap.paisIso = "";
    }

    String primeiroTexto(JSONObject o, String... chaves) {
        for (String chave : chaves) {
            String valor = o.optString(chave, "").trim();
            if (!valor.isEmpty() && !"null".equalsIgnoreCase(valor)) return valor;
        }
        return "";
    }

    boolean faltaPaisOuNomeAeroporto(CandidatoRota candidato) {
        for (Aeroporto ap : candidato.aeroportos)
            if (paisPortugues(ap).isEmpty() || nomeAeroportoPortugues(ap).isEmpty())
                return true;
        return false;
    }

    void completarDadosAeroportos(CandidatoRota destino, CandidatoRota fonte) {
        for (Aeroporto ap : destino.aeroportos) {
            for (Aeroporto outro : fonte.aeroportos) {
                boolean mesmo = (!ap.iata.isEmpty() && ap.iata.equals(outro.iata))
                        || (!ap.icao.isEmpty() && ap.icao.equals(outro.icao));
                if (!mesmo) continue;
                if (paisPortugues(ap).isEmpty()) {
                    ap.pais = outro.pais;
                    ap.paisIso = outro.paisIso;
                }
                // Só completa com o nome que a outra fonte realmente informou.
                if (nomeAeroportoPortugues(ap).isEmpty()
                        && !nomeAeroportoPortugues(outro).isEmpty())
                    ap.nome = outro.nome;
                if (ap.cidade.isEmpty()) ap.cidade = outro.cidade;
                if (ap.iata.isEmpty()) ap.iata = outro.iata;
                if (ap.icao.isEmpty()) ap.icao = outro.icao;
                if (Double.isNaN(ap.lat)) ap.lat = outro.lat;
                if (Double.isNaN(ap.lon)) ap.lon = outro.lon;
                break;
            }
        }
    }

    String paisPortugues(Aeroporto ap) {
        if (ap.paisIso.length() == 2) {
            String nome = new Locale("", ap.paisIso)
                    .getDisplayCountry(new Locale("pt", "BR")).trim();
            if (!nome.isEmpty() && !nome.equalsIgnoreCase(ap.paisIso)) return nome;
        }
        String traduzido = traduzirPais(ap.pais);
        if (!traduzido.isEmpty()) return traduzido;
        return paisPorCodigoAeroporto(ap);
    }

    String traduzirPais(String pais) {
        if (pais == null) return "";
        switch (pais.trim().toLowerCase(Locale.ROOT)) {
            case "brazil": return "Brasil";
            case "argentina": return "Argentina";
            case "south africa": return "África do Sul";
            case "united states": case "united states of america": case "usa": return "Estados Unidos";
            case "united kingdom": case "great britain": return "Reino Unido";
            case "france": return "França";
            case "spain": return "Espanha";
            case "portugal": return "Portugal";
            case "italy": return "Itália";
            case "germany": return "Alemanha";
            case "netherlands": return "Países Baixos";
            case "belgium": return "Bélgica";
            case "switzerland": return "Suíça";
            case "austria": return "Áustria";
            case "denmark": return "Dinamarca";
            case "norway": return "Noruega";
            case "sweden": return "Suécia";
            case "finland": return "Finlândia";
            case "ireland": return "Irlanda";
            case "poland": return "Polônia";
            case "czech republic": case "czechia": return "Tchéquia";
            case "hungary": return "Hungria";
            case "romania": return "Romênia";
            case "bulgaria": return "Bulgária";
            case "greece": return "Grécia";
            case "turkey": case "türkiye": return "Turquia";
            case "russia": case "russian federation": return "Rússia";
            case "ukraine": return "Ucrânia";
            case "united arab emirates": return "Emirados Árabes Unidos";
            case "qatar": return "Catar";
            case "saudi arabia": return "Arábia Saudita";
            case "israel": return "Israel";
            case "egypt": return "Egito";
            case "morocco": return "Marrocos";
            case "algeria": return "Argélia";
            case "tunisia": return "Tunísia";
            case "libya": return "Líbia";
            case "angola": return "Angola";
            case "mozambique": return "Moçambique";
            case "namibia": return "Namíbia";
            case "botswana": return "Botsuana";
            case "zambia": return "Zâmbia";
            case "tanzania": return "Tanzânia";
            case "kenya": return "Quênia";
            case "ethiopia": return "Etiópia";
            case "nigeria": return "Nigéria";
            case "ghana": return "Gana";
            case "senegal": return "Senegal";
            case "chile": return "Chile";
            case "peru": return "Peru";
            case "colombia": return "Colômbia";
            case "ecuador": return "Equador";
            case "bolivia": return "Bolívia";
            case "paraguay": return "Paraguai";
            case "uruguay": return "Uruguai";
            case "venezuela": return "Venezuela";
            case "guyana": return "Guiana";
            case "suriname": return "Suriname";
            case "french guiana": return "Guiana Francesa";
            case "panama": return "Panamá";
            case "costa rica": return "Costa Rica";
            case "mexico": return "México";
            case "cuba": return "Cuba";
            case "dominican republic": return "República Dominicana";
            case "haiti": return "Haiti";
            case "jamaica": return "Jamaica";
            case "bahamas": return "Bahamas";
            case "canada": return "Canadá";
            case "japan": return "Japão";
            case "south korea": case "korea, republic of": return "Coreia do Sul";
            case "china": return "China";
            case "hong kong": return "Hong Kong";
            case "taiwan": return "Taiwan";
            case "thailand": return "Tailândia";
            case "vietnam": case "viet nam": return "Vietnã";
            case "malaysia": return "Malásia";
            case "singapore": return "Singapura";
            case "indonesia": return "Indonésia";
            case "philippines": return "Filipinas";
            case "india": return "Índia";
            case "pakistan": return "Paquistão";
            case "sri lanka": return "Sri Lanka";
            case "bangladesh": return "Bangladesh";
            case "nepal": return "Nepal";
            case "australia": return "Austrália";
            case "new zealand": return "Nova Zelândia";
            default: return pais.trim();
        }
    }

    String paisPorCodigoAeroporto(Aeroporto ap) {
        // Reserva quando a fonte não manda o país: prefixo ICAO do aeroporto.
        String icao = ap.icao == null ? "" : ap.icao.toUpperCase(Locale.ROOT);
        if (icao.length() >= 2) {
            String p2 = icao.substring(0, 2);
            switch (p2) {
                case "SA": return "Argentina";
                case "SB": case "SD": case "SI": case "SJ": case "SN": case "SS": case "SW": return "Brasil";
                case "SC": return "Chile";
                case "SE": return "Equador";
                case "SG": return "Paraguai";
                case "SK": return "Colômbia";
                case "SL": return "Bolívia";
                case "SM": return "Suriname";
                case "SO": return "Guiana Francesa";
                case "SP": return "Peru";
                case "SU": return "Uruguai";
                case "SV": return "Venezuela";
                case "SY": return "Guiana";
                case "MP": return "Panamá";
                case "MR": return "Costa Rica";
                case "MG": return "Guatemala";
                case "MH": return "Honduras";
                case "MN": return "Nicarágua";
                case "MS": return "El Salvador";
                case "MM": return "México";
                case "MU": return "Cuba";
                case "MD": return "República Dominicana";
                case "MT": return "Haiti";
                case "MK": return "Jamaica";
                case "MY": return "Bahamas";
                case "EG": return "Reino Unido";
                case "EI": return "Irlanda";
                case "LF": return "França";
                case "LE": return "Espanha";
                case "LP": return "Portugal";
                case "LI": return "Itália";
                case "ED": case "ET": return "Alemanha";
                case "EH": return "Países Baixos";
                case "EB": return "Bélgica";
                case "LS": return "Suíça";
                case "LO": return "Áustria";
                case "EK": return "Dinamarca";
                case "EN": return "Noruega";
                case "ES": return "Suécia";
                case "EF": return "Finlândia";
                case "EP": return "Polônia";
                case "LK": return "Tchéquia";
                case "LH": return "Hungria";
                case "LR": return "Romênia";
                case "LB": return "Bulgária";
                case "LG": return "Grécia";
                case "LT": return "Turquia";
                case "UU": return "Rússia";
                case "UK": return "Ucrânia";
                case "OM": return "Emirados Árabes Unidos";
                case "OT": return "Catar";
                case "OE": return "Arábia Saudita";
                case "LL": return "Israel";
                case "HE": return "Egito";
                case "FA": return "África do Sul";
                case "FY": return "Namíbia";
                case "FB": return "Botsuana";
                case "FQ": return "Moçambique";
                case "FL": return "Zâmbia";
                case "FZ": return "RD Congo";
                case "FN": return "Angola";
                case "HT": return "Tanzânia";
                case "HK": return "Quênia";
                case "HA": return "Etiópia";
                case "DN": return "Nigéria";
                case "DG": return "Gana";
                case "DI": return "Costa do Marfim";
                case "GO": return "Senegal";
                case "GM": return "Marrocos";
                case "DA": return "Argélia";
                case "DT": return "Tunísia";
                case "HL": return "Líbia";
                case "RJ": case "RO": return "Japão";
                case "RK": return "Coreia do Sul";
                case "ZB": case "ZG": case "ZH": case "ZJ": case "ZL": case "ZP":
                case "ZS": case "ZU": case "ZW": return "China";
                case "VH": return "Hong Kong";
                case "RC": return "Taiwan";
                case "VT": return "Tailândia";
                case "VV": return "Vietnã";
                case "WM": return "Malásia";
                case "WS": return "Singapura";
                case "WI": case "WA": return "Indonésia";
                case "RP": return "Filipinas";
                case "VA": case "VE": case "VI": case "VO": return "Índia";
                case "OP": return "Paquistão";
                case "VC": return "Sri Lanka";
                case "VG": return "Bangladesh";
                case "VN": return "Nepal";
                case "NZ": return "Nova Zelândia";
                default: break;
            }
            if (icao.startsWith("K")) return "Estados Unidos";
            if (icao.startsWith("C")) return "Canadá";
            if (icao.startsWith("Y")) return "Austrália";
        }
        // Exemplos que motivaram a melhoria e aeroportos frequentes sem ICAO na fonte.
        switch (ap.iata == null ? "" : ap.iata.toUpperCase(Locale.ROOT)) {
            case "FTE": case "EZE": case "AEP": case "COR": case "MDZ": return "Argentina";
            case "CPT": case "JNB": case "DUR": return "África do Sul";
            case "GRU": case "GIG": case "BSB": case "CGH": case "SDU": return "Brasil";
            default: return "";
        }
    }

    boolean rotaCombina(CandidatoRota candidato, double lat, double lon, double rumo, boolean solo) {
        if (candidato == null || candidato.aeroportos.size() < 2) return false;
        boolean temCoordenadas = false;
        for (Aeroporto ap : candidato.aeroportos) {
            if (!Double.isNaN(ap.lat) && !Double.isNaN(ap.lon)) {
                temCoordenadas = true;
                if (solo && distanciaKm(lat, lon, ap.lat, ap.lon) <= 25) return true;
            }
        }
        if (!temCoordenadas) return true;
        if (solo) return false;

        for (int i = 0; i + 1 < candidato.aeroportos.size(); i++) {
            Aeroporto origem = candidato.aeroportos.get(i);
            Aeroporto destino = candidato.aeroportos.get(i + 1);
            if (Double.isNaN(origem.lat) || Double.isNaN(origem.lon)
                    || Double.isNaN(destino.lat) || Double.isNaN(destino.lon)) continue;
            double dRota = distanciaKm(origem.lat, origem.lon, destino.lat, destino.lon);
            double dOrigem = distanciaKm(lat, lon, origem.lat, origem.lon);
            double dDestino = distanciaKm(lat, lon, destino.lat, destino.lon);
            double excesso = dOrigem + dDestino - dRota;
            double limiteExcesso = Math.max(120, dRota * 0.25);
            double limitePonta = dRota + Math.max(150, dRota * 0.20);
            if (excesso > limiteExcesso || dOrigem > limitePonta || dDestino > limitePonta)
                continue;
            if (rumo >= 0 && dOrigem > 150 && dDestino > 150) {
                double rumoDestino = rumoGraus(lat, lon, destino.lat, destino.lon);
                double diferenca = Math.abs((rumo - rumoDestino + 540) % 360 - 180);
                if (diferenca > 150) continue;
            }
            return true;
        }
        return false;
    }

    void aplicarRota(Aviao a, RotaCache cache) {
        a.rotaIncompativel = false;
        for (CandidatoRota candidato : cache.candidatos) {
            if (rotaCombina(candidato, a.lat, a.lon, a.rumo, a.solo)) {
                a.rotaEstado = ROTA_ACHADA;
                a.rotaTexto = textoRota(candidato);
                a.rotaDetalhe = detalheRota(candidato);
                return;
            }
        }
        a.rotaTexto = "";
        a.rotaDetalhe = "";
        if (!cache.candidatos.isEmpty()) {
            a.rotaEstado = ROTA_NAO_ACHADA;
            a.rotaIncompativel = true;
        } else {
            a.rotaEstado = cache.estadoSemRota;
        }
    }

    String corrigirCidade(String cidade) {
        if ("Sao Paulo".equals(cidade)) return "São Paulo";
        if ("Brasilia".equals(cidade)) return "Brasília";
        if ("Goiania".equals(cidade)) return "Goiânia";
        if ("Belem".equals(cidade)) return "Belém";
        if ("Vitoria".equals(cidade)) return "Vitória";
        if ("Florianopolis".equals(cidade)) return "Florianópolis";
        if ("Cuiaba".equals(cidade)) return "Cuiabá";
        if ("Joao Pessoa".equals(cidade)) return "João Pessoa";
        if ("Sao Luis".equals(cidade)) return "São Luís";
        if ("Cape Town".equals(cidade)) return "Cidade do Cabo";
        if ("Lisbon".equals(cidade)) return "Lisboa";
        if ("Rosario".equals(cidade)) return "Rosário";
        if ("Juazeiro Do Norte".equals(cidade)) return "Juazeiro do Norte";
        return cidade;
    }

    String nomeAeroportoPortugues(Aeroporto ap) {
        if (ap.nome == null) return "";
        String bruto = ap.nome.trim().replaceAll("\\s+", " ");
        if (bruto.isEmpty() || bruto.equalsIgnoreCase(ap.iata)
                || bruto.equalsIgnoreCase(ap.icao))
            return "";

        String base = bruto;
        boolean internacional = false;
        String minusculo = base.toLowerCase(Locale.ROOT);
        String[] sufixosInternacionais = {
                " international airport", " intl. airport", " intl airport",
                " international", " intl.", " intl"
        };
        for (String sufixo : sufixosInternacionais) {
            if (minusculo.endsWith(sufixo)) {
                base = base.substring(0, base.length() - sufixo.length()).trim();
                internacional = true;
                minusculo = base.toLowerCase(Locale.ROOT);
                break;
            }
        }
        if (!internacional) {
            String[] sufixos = {" airport", " aerodrome", " airfield"};
            for (String sufixo : sufixos) {
                if (minusculo.endsWith(sufixo)) {
                    base = base.substring(0, base.length() - sufixo.length()).trim();
                    break;
                }
            }
        }

        // Traduz só os termos genéricos e nomes de cidade conhecidos;
        // o nome próprio do aeroporto continua sendo o que a fonte mandou.
        base = base.replace("Sao Paulo", "São Paulo")
                .replace("Brasilia", "Brasília")
                .replace("Goiania", "Goiânia")
                .replace("Belem", "Belém")
                .replace("Vitoria", "Vitória")
                .replace("Florianopolis", "Florianópolis")
                .replace("Cuiaba", "Cuiabá")
                .replace("Joao Pessoa", "João Pessoa")
                .replace("Sao Luis", "São Luís")
                .replace("Cape Town", "Cidade do Cabo")
                .replace("Lisbon", "Lisboa")
                .replace("Rosario", "Rosário")
                .replace("Governor", "Governador")
                .replace("Deputy", "Deputado")
                .replace("International", "Internacional")
                .replace("Airport", "Aeroporto")
                .trim();
        while (base.endsWith("-") || base.endsWith("–") || base.endsWith(","))
            base = base.substring(0, base.length() - 1).trim();
        if (base.isEmpty() || base.equalsIgnoreCase(ap.iata)
                || base.equalsIgnoreCase(ap.icao))
            return "";

        // Se a fonte só repetiu a cidade, isso não identifica o aeroporto
        // (ex.: "São Paulo" não diz se é Guarulhos ou Congonhas).
        String cidade = corrigirCidade(ap.cidade == null ? "" : ap.cidade.trim());
        if (!cidade.isEmpty() && base.equalsIgnoreCase(cidade)) return "";

        if (base.toLowerCase(Locale.ROOT).startsWith("aeroporto")) return base;
        return "Aeroporto " + (internacional ? "Internacional " : "") + "de " + base;
    }

    String nomeCurtoAeroporto(Aeroporto ap) {
        String aeroporto = nomeAeroportoPortugues(ap);
        String nome = !ap.cidade.isEmpty() ? corrigirCidade(ap.cidade) : aeroporto;
        String codigo = !ap.iata.isEmpty() ? ap.iata : ap.icao;
        if (nome.isEmpty()) nome = codigo;
        String pais = paisPortugues(ap);
        if (!pais.isEmpty() && !nome.toLowerCase(Locale.ROOT)
                .contains(pais.toLowerCase(Locale.ROOT))) {
            nome = nome + ", " + pais;
        }
        if (!aeroporto.isEmpty() && !nome.equals(aeroporto)
                && !nome.toLowerCase(Locale.ROOT)
                        .contains(aeroporto.toLowerCase(Locale.ROOT))) {
            nome = nome + " — " + aeroporto;
        }
        if (!codigo.isEmpty() && !nome.equals(codigo)) return nome + " (" + codigo + ")";
        return nome;
    }

    String textoRota(CandidatoRota candidato) {
        // Frase curta e clara: de onde saiu e pra onde vai
        int n = candidato.aeroportos.size();
        StringBuilder s = new StringBuilder();
        s.append("Saiu de ").append(nomeCurtoAeroporto(candidato.aeroportos.get(0)));
        for (int i = 1; i + 1 < n; i++)
            s.append(", passa em ").append(nomeCurtoAeroporto(candidato.aeroportos.get(i)));
        s.append(" — indo pra ").append(nomeCurtoAeroporto(candidato.aeroportos.get(n - 1)));
        return s.toString();
    }

    String detalheRota(CandidatoRota candidato) {
        // Uma vez só, em linhas separadas: saiu / passa / indo pra
        int n = candidato.aeroportos.size();
        StringBuilder s = new StringBuilder();
        s.append("\n🧭 Saiu de ").append(nomeCurtoAeroporto(candidato.aeroportos.get(0)));
        for (int i = 1; i + 1 < n; i++)
            s.append("\n🛬 Passa em ").append(nomeCurtoAeroporto(candidato.aeroportos.get(i)));
        s.append("\n🏁 Indo pra ").append(nomeCurtoAeroporto(candidato.aeroportos.get(n - 1)));
        s.append("\n(Rota provável pelo número do voo.)");
        return s.toString();
    }
    static double distanciaKm(double la1, double lo1, double la2, double lo2) {
        double dLa = Math.toRadians(la2 - la1), dLo = Math.toRadians(lo2 - lo1);
        double h = Math.sin(dLa / 2) * Math.sin(dLa / 2)
                + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2))
                * Math.sin(dLo / 2) * Math.sin(dLo / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h));
    }
    static double rumoGraus(double la1, double lo1, double la2, double lo2) {
        double dLo = Math.toRadians(lo2 - lo1);
        double y = Math.sin(dLo) * Math.cos(Math.toRadians(la2));
        double x = Math.cos(Math.toRadians(la1)) * Math.sin(Math.toRadians(la2))
                - Math.sin(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.cos(dLo);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }
    static String cardeal(double g) {
        String[] n = {"Norte", "Nordeste", "Leste", "Sudeste", "Sul", "Sudoeste", "Oeste", "Noroeste"};
        return n[(int) Math.round(g / 45.0) % 8];
    }
    String fmt(double v, int casas) {
        return String.format(Locale.getDefault(), "%." + casas + "f", v);
    }

    String companhia(String voo) {
        if (voo == null || voo.length() < 3) return "";
        String c = voo.substring(0, 3).toUpperCase(Locale.ROOT);
        switch (c) {
            case "GLO": return "Gol";
            case "AZU": return "Azul";
            case "TAM": case "LAN": return "LATAM";
            case "THY": return "Turkish Airlines";
            case "AAL": return "American Airlines";
            case "UAL": return "United";
            case "DAL": return "Delta";
            case "AFR": return "Air France";
            case "DLH": return "Lufthansa";
            case "KLM": return "KLM";
            case "IBE": return "Iberia";
            case "TAP": return "TAP";
            case "UAE": return "Emirates";
            case "QTR": return "Qatar Airways";
            case "AVA": return "Avianca";
            case "ARG": return "Aerolíneas Argentinas";
            case "CMP": return "Copa Airlines";
            case "AMX": return "Aeroméxico";
            case "ACA": return "Air Canada";
            case "BAW": return "British Airways";
            case "SWR": return "Swiss";
            case "ETD": return "Etihad";
            case "ETH": return "Ethiopian Airlines";
            case "FDX": return "FedEx (carga)";
            case "UPS": return "UPS (carga)";
            case "GTI": return "Atlas Air (carga)";
            case "CLX": return "Cargolux (carga)";
            case "ABX": return "ABX Air (carga)";
            default: return "";
        }
    }
    String modelo(String tipo) {
        if (tipo == null) return "";
        switch (tipo.toUpperCase(Locale.ROOT)) {
            case "B38M": return "Boeing 737 MAX 8";
            case "B39M": return "Boeing 737 MAX 9";
            case "B738": return "Boeing 737-800";
            case "B737": return "Boeing 737";
            case "B763": return "Boeing 767-300";
            case "B77W": return "Boeing 777-300ER";
            case "B788": return "Boeing 787-8 Dreamliner";
            case "B789": return "Boeing 787-9 Dreamliner";
            case "A319": return "Airbus A319";
            case "A320": return "Airbus A320";
            case "A20N": return "Airbus A320neo";
            case "A321": return "Airbus A321";
            case "A21N": return "Airbus A321neo";
            case "A332": return "Airbus A330-200";
            case "A333": return "Airbus A330-300";
            case "A339": return "Airbus A330-900neo";
            case "A359": return "Airbus A350-900";
            case "E190": return "Embraer E190";
            case "E195": return "Embraer E195";
            case "E290": return "Embraer E190-E2";
            case "E295": return "Embraer E195-E2";
            case "AT45": return "ATR 42 (hélice)";
            case "AT76": return "ATR 72 (hélice)";
            case "E50P": return "Embraer Phenom 100 (jatinho particular)";
            case "E55P": return "Embraer Phenom 300 (jatinho particular)";
            case "E35L": return "Embraer Legacy (jatinho particular)";
            case "GL5T": case "GLEX": return "Bombardier Global (jatinho particular)";
            case "C152": return "Cessna 152 (escola)";
            case "C172": return "Cessna 172 (escola)";
            case "C182": return "Cessna 182";
            case "C208": return "Cessna Caravan (hélice)";
            case "PA28": return "Piper Cherokee (escola)";
            case "BE20": return "Beechcraft King Air (hélice)";
            case "PC12": return "Pilatus PC-12 (hélice)";
            case "AT5T": case "AT8T": return "Air Tractor (agrícola)";
            case "H125": case "AS50": return "Airbus H125 (helicóptero)";
            case "H130": case "EC30": return "Airbus H130 (helicóptero)";
            case "EC35": return "Airbus H135 (helicóptero)";
            case "B06": return "Bell 206 (helicóptero)";
            case "R44": return "Robinson R44 (helicóptero)";
            case "R66": return "Robinson R66 (helicóptero)";
            case "S76": return "Sikorsky S-76 (helicóptero)";
            default: return "";
        }
    }
    String traducaoCodigos(Aviao a) {
        StringBuilder t = new StringBuilder();
        String comp = companhia(a.voo);
        String reg = a.registro == null ? "" : a.registro.toUpperCase(Locale.ROOT);
        if (!comp.isEmpty()) {
            t.append("🏢 ").append(a.voo.substring(0, 3).toUpperCase(Locale.ROOT))
             .append(" = ").append(comp);
        } else if (reg.startsWith("PT-") || reg.startsWith("PR-") || reg.startsWith("PS-")
                || reg.startsWith("PP-") || reg.startsWith("PU-")) {
            t.append("🏷️ ").append(reg).append(" = matrícula brasileira (a placa do avião)");
        } else if (reg.startsWith("N") && reg.length() > 2) {
            t.append("🏷️ ").append(reg).append(" = matrícula americana (a placa do avião)");
        }
        String mod = modelo(a.tipo);
        if (!mod.isEmpty()) {
            if (t.length() > 0) t.append("\n");
            t.append("🛩️ ").append(a.tipo.toUpperCase(Locale.ROOT)).append(" = ").append(mod);
        }
        return t.toString();
    }
    String linhaAviao(Aviao a) {
        if (temPosicao) {
            double[] agora = a.latLonAgora();
            a.distKm = distanciaKm(centroLat, centroLon, agora[0], agora[1]);
            a.rumoDeMim = rumoGraus(centroLat, centroLon, agora[0], agora[1]);
        }
        StringBuilder s = new StringBuilder();
        s.append("✈️ ").append(a.voo);
        if (!a.registro.isEmpty() && !a.registro.equals(a.voo)) s.append("  •  ").append(a.registro);
        if (!a.tipo.isEmpty()) s.append("  •  ").append(a.tipo);
        if (!a.paisOrigem.isEmpty()) s.append("  •  ").append(a.paisOrigem);
        String tradLista = traducaoCodigos(a);
        if (!tradLista.isEmpty()) s.append("\n").append(tradLista);
        s.append("\n📍 Está a ").append(fmt(a.distKm, a.distKm < 10 ? 1 : 0))
         .append(" km daqui, pro lado ").append(cardeal(a.rumoDeMim));
        if (a.solo) s.append("  •  no solo");
        else if (a.altM >= 0) s.append("  •  altura ").append(fmt(a.altM, 0)).append(" m (")
                .append(fmt(a.altM / 0.3048, 0)).append(" pés)");
        if (a.velKmh >= 0) s.append("  •  ").append(fmt(a.velKmh, 0)).append(" km/h");
        if (a.rotaEstado == ROTA_ACHADA && !a.rotaTexto.isEmpty()) {
            s.append("\n🧭 ").append(a.rotaTexto);
        } else if (a.rotaEstado == ROTA_PROCURANDO) {
            s.append("\n🧭 Procurando de onde saiu e pra onde vai…");
        } else if (a.rotaEstado == ROTA_NAO_ACHADA) {
            s.append("\n🧭 Não achei de onde saiu nem pra onde vai");
        } else if (a.rotaEstado == ROTA_ERRO) {
            s.append("\n🧭 Não consegui procurar a rota agora");
        } else if (vooElegivelParaRota(a)) {
            s.append("\n🧭 Toque pra procurar de onde saiu e pra onde vai");
        }
        return s.toString();
    }

    // Reaproveita os cartões que já estão na tela: atualizar só troca o
    // texto de quem mudou, sem reconstruir a lista inteira (era outra
    // causa da tremidinha a cada atualização).
    void desenharLista() {
        if (avioes.isEmpty()) {
            for (TextView t : cartoesLista.values()) lista.removeView(t);
            cartoesLista.clear();
            if (cartaoVazio == null)
                cartaoVazio = texto("", 14, Color.parseColor("#94A3B8"), false);
            setTextoSeMudou(cartaoVazio, !temPosicao
                    ? "Toque em 📍 Minha posição para começar."
                    : !ultimoErro.isEmpty()
                        ? "Não consegui buscar agora. Vou tentar de novo sozinho."
                        : ultimaBuscaBoaEm == 0
                            ? "Buscando aviões…"
                            : raioKm != raioUltimaBoa
                                ? "Ainda não consegui buscar esse raio."
                                : "Nenhum avião agora nesse raio.");
            if (cartaoVazio.getParent() == null) lista.addView(cartaoVazio);
            return;
        }
        if (cartaoVazio != null && cartaoVazio.getParent() != null)
            lista.removeView(cartaoVazio);
        java.util.Set<String> vivas = new java.util.HashSet<>();
        for (Aviao a : avioes) vivas.add(a.chave());
        java.util.Iterator<Map.Entry<String, TextView>> it =
                cartoesLista.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, TextView> e = it.next();
            if (!vivas.contains(e.getKey())) {
                lista.removeView(e.getValue());
                it.remove();
            }
        }
        for (int i = 0; i < avioes.size(); i++) {
            Aviao a = avioes.get(i);
            TextView t = cartoesLista.get(a.chave());
            if (t == null) {
                t = texto("", 15, Color.parseColor("#E2E8F0"), false);
                t.setPadding(dp(10), dp(10), dp(10), dp(10));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                p.setMargins(0, dp(4), 0, dp(4));
                t.setLayoutParams(p);
                cartoesLista.put(a.chave(), t);
            }
            final Aviao alvo = a;
            t.setOnClickListener(v -> selecionar(alvo));
            setTextoSeMudou(t, linhaAviao(a));
            int corFundo = a == selecionado
                    ? Color.parseColor("#1E3A5F") : Color.parseColor("#0F2242");
            int corTexto = a == selecionado
                    ? Color.parseColor("#FEF9C3") : Color.parseColor("#E2E8F0");
            if (!Integer.valueOf(corFundo).equals(t.getTag())) {
                t.setBackgroundColor(corFundo);
                t.setTextColor(corTexto);
                t.setTag(corFundo);
            }
            if (i >= lista.getChildCount() || lista.getChildAt(i) != t) {
                lista.removeView(t);
                lista.addView(t, Math.min(i, lista.getChildCount()));
            }
        }
    }

    void atualizarTextosLista() {
        for (Aviao a : avioes) {
            TextView t = cartoesLista.get(a.chave());
            if (t != null) setTextoSeMudou(t, linhaAviao(a));
        }
    }

    void selecionar(Aviao a) {
        // Tocar de novo no mesmo avião desmarca: volta à cor normal e
        // o detalhe fecha. Tocar em outro troca a seleção.
        selecionado = (a == selecionado) ? null : a;
        if (selecionado != null && !exemplo) prepararRotas();
        desenharLista();
        mapa.invalidate();
        mostrarDetalhe();
    }

    // Faixas de altura em português simples, combinando com o número:
    // 762 m é baixo, não "bem alto no céu".
    String textoAltura(Aviao a) {
        if (a.solo || a.altM < 0) return "";
        if (a.altM <= 300) return ", bem baixo, perto do horizonte";
        if (a.altM <= 1500) return ", baixo no céu";
        if (a.altM <= 4000) return ", em altura média";
        if (a.altM <= 8000) return ", alto no céu";
        return ", bem alto no céu";
    }

    void mostrarDetalhe() {
        if (selecionado == null) {
            setTextoSeMudou(detalhe, "");
            if (btnBuscarVoo != null) btnBuscarVoo.setVisibility(View.INVISIBLE);
            return;
        }
        Aviao a = selecionado;
        if (temPosicao) {
            double[] agora = a.latLonAgora();
            a.distKm = distanciaKm(centroLat, centroLon, agora[0], agora[1]);
            a.rumoDeMim = rumoGraus(centroLat, centroLon, agora[0], agora[1]);
        }
        StringBuilder s = new StringBuilder();
        s.append("👉 ").append(a.voo);
        if (!a.registro.isEmpty() && !a.registro.equals(a.voo)) s.append("  •  ").append(a.registro);
        if (!a.tipo.isEmpty()) s.append("  •  ").append(a.tipo);
        String tradDetalhe = traducaoCodigos(a);
        if (!tradDetalhe.isEmpty()) s.append("\n").append(tradDetalhe);
        if (a.rotaEstado == ROTA_ACHADA && !a.rotaDetalhe.isEmpty()) {
            s.append(a.rotaDetalhe);
        } else if (a.rotaEstado == ROTA_PROCURANDO) {
            s.append("\n🧭 Procurando de onde saiu e pra onde vai…");
        } else if (!exemplo && a.rotaIncompativel) {
            s.append("\n🧭 Não achei uma rota que combine com onde ele está agora, então não mostro pra não enganar. Use o botão pra buscar esse voo.");
        } else if (!exemplo && a.rotaEstado == ROTA_NAO_ACHADA) {
            s.append("\n🧭 Não achei de onde saiu nem pra onde vai. Use o botão pra buscar na internet.");
        } else if (!exemplo && a.rotaEstado == ROTA_ERRO) {
            s.append("\n🧭 Não consegui procurar a rota agora. Use o botão pra buscar na internet.");
        } else if (!exemplo && !vooElegivelParaRota(a)) {
            s.append("\n🧭 Esse parece avião particular, helicóptero ou voo sem número de companhia, então não tem rota na fonte pública. Use o botão pra buscar pela matrícula.");
        }
        s.append("\n👀 Pra olhar: pro lado ").append(cardeal(a.rumoDeMim))
         .append(textoAltura(a))
         .append(". Está a ").append(fmt(a.distKm, 1)).append(" km daqui.");
        if (!exemplo && a.vistoEmMs > 0
                && System.currentTimeMillis() - a.vistoEmMs > 25000)
            s.append("\n📡 Sinal fraco agora: mostrando a última posição que chegou.");
        if (a.solo) s.append("\nEstá no solo.");
        else if (a.altM >= 0) s.append("\nAltura ").append(fmt(a.altM, 0)).append(" m (")
                .append(fmt(a.altM / 0.3048, 0)).append(" pés)");
        if (a.velKmh >= 0) s.append(a.solo || a.altM < 0 ? "\n" : "  •  ")
                .append(fmt(a.velKmh, 0)).append(" km/h");
        setTextoSeMudou(detalhe, s.toString());
        if (btnBuscarVoo != null) {
            btnBuscarVoo.setVisibility(!exemplo && a.rotaEstado != ROTA_ACHADA
                    ? View.VISIBLE : View.INVISIBLE);
        }
    }

    void buscarVooNaInternet() {
        if (selecionado == null) return;
        Aviao a = selecionado;
        String termo = vooElegivelParaRota(a)
                ? a.voo + " voo origem destino"
                : (!a.registro.isEmpty() ? a.registro : a.voo) + " avião";
        try {
            String q = URLEncoder.encode(termo, "UTF-8");
            Intent i = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=" + q));
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Não consegui abrir a busca agora.", Toast.LENGTH_LONG).show();
        }
    }

    void compartilhar() {
        if (!temPosicao && !exemplo) {
            Toast.makeText(this, "Toque em 📍 Minha posição primeiro.", Toast.LENGTH_LONG).show();
            return;
        }
        StringBuilder s = new StringBuilder();
        s.append("✈️ Aviões perto de ").append(centroNome)
         .append(" (raio ").append(raioKm).append(" km) — Kevin Avião\n");
        if (avioes.isEmpty()) s.append("Nenhum avião transmitindo agora.");
        for (Aviao a : avioes) s.append("\n").append(linhaAviao(a)).append("\n");
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, s.toString());
        startActivity(Intent.createChooser(i, "Compartilhar aviões"));
    }

    void minhaPosicao() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            aguardandoPosicao = true;
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 7);
            return;
        }
        usarLocalizacao();
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != 7) return;
        boolean concedida = false;
        for (int r : res) if (r == PackageManager.PERMISSION_GRANTED) concedida = true;
        if (concedida) usarLocalizacao();
        else semLocalizacao("Sem permissão de localização não dá para mostrar os aviões perto de você. Toque em 📍 Minha posição e permita a localização.");
    }
    void semLocalizacao(String msg) {
        aguardandoPosicao = false;
        if (!temPosicao) {
            avioes.clear(); selecionado = null; exemplo = false;
            desenharLista(); mapa.invalidate(); mostrarDetalhe();
        }
        pedirLocalizacao(msg);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
    void usarLocalizacao() {
        aguardandoPosicao = true;
        status.setText("Procurando sua posição para mostrar aviões perto de você…");
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            Location melhor = null;
            for (String prov : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                try {
                    Location l = lm.getLastKnownLocation(prov);
                    if (l != null && (melhor == null || l.getTime() > melhor.getTime())) melhor = l;
                } catch (Exception ignored) {}
            }
            if (melhor != null) { aplicarPosicao(melhor); return; }
            Toast.makeText(this, "Procurando sua posição…", Toast.LENGTH_SHORT).show();
            if (ouvintePosicao != null) {
                try { lm.removeUpdates(ouvintePosicao); } catch (Exception ignored) {}
            }
            LocationListener ouvinte = new LocationListener() {
                public void onLocationChanged(Location l) {
                    lm.removeUpdates(this);
                    if (ouvintePosicao == this) ouvintePosicao = null;
                    aplicarPosicao(l);
                }
                public void onProviderDisabled(String p) {}
                public void onProviderEnabled(String p) {}
                public void onStatusChanged(String p, int s, Bundle e) {}
            };
            ouvintePosicao = ouvinte;
            boolean pediu = false;
            for (String prov : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                try {
                    if (lm.isProviderEnabled(prov)) {
                        lm.requestLocationUpdates(prov, 0, 0, ouvinte, Looper.getMainLooper());
                        pediu = true;
                    }
                } catch (Exception ignored) {}
            }
            if (!pediu) {
                ouvintePosicao = null;
                semLocalizacao("A localização do aparelho está desligada. Ligue a localização e toque em 📍 Minha posição de novo.");
                return;
            }
            handler.postDelayed(() -> {
                if (aguardandoPosicao && !temPosicao) {
                    aguardandoPosicao = false;
                    pedirLocalizacao("O GPS ainda não achou sua posição. Confira se a localização está ligada, chegue perto de uma janela e toque em 📍 Minha posição de novo. Se a posição chegar, os aviões aparecem sozinhos.");
                }
            }, 20000);
        } catch (SecurityException e) {
            semLocalizacao("Sem permissão de localização não dá para mostrar os aviões perto de você. Toque em 📍 Minha posição e permita a localização.");
        }
    }
    void aplicarPosicao(Location l) {
        aguardandoPosicao = false;
        temPosicao = true;
        centroLat = l.getLatitude(); centroLon = l.getLongitude();
        centroNome = "minha posição";
        exemplo = false;
        geracaoBusca++;
        filtrarForaDoRaio();
        handler.removeCallbacks(buscaAgrupada);
        Toast.makeText(this, "Centro do mapa: sua posição (não fica salva).", Toast.LENGTH_SHORT).show();
        buscarInterno(BUSCA_FORCAR);
    }

    class MapaView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean quadroAgendado = false;
        void agendarQuadro() {
            if (quadroAgendado) return; // um redesenho por vez, sem acumular
            quadroAgendado = true;
            postInvalidateDelayed(33); // ~30 quadros/s: movimento contínuo
        }
        MapaView() { super(MainActivity.this); setBackgroundColor(Color.parseColor("#0A1E3D")); }

        float[] xy(Aviao a, float cx, float cy, float escala) {
            double[] agora = a.latLonAgora();
            double dxKm = (agora[1] - centroLon) * 111.0 * Math.cos(Math.toRadians(centroLat));
            double dyKm = (agora[0] - centroLat) * 111.0;
            double dx = dxKm * escala;
            double dy = -dyKm * escala;
            double giro = giroMapaGraus();
            if (giro != 0) {
                // Girar comigo: quem está na direção pra onde a pessoa está
                // virada cai na parte de cima do mapa. O toque usa esta
                // mesma conta, então selecionar continua certo girado.
                double rad = Math.toRadians(-giro);
                double cos = Math.cos(rad), sen = Math.sin(rad);
                double giradoX = dx * cos - dy * sen;
                double giradoY = dx * sen + dy * cos;
                dx = giradoX; dy = giradoY;
            }
            return new float[]{cx + (float) dx, cy + (float) dy};
        }
        // Ponto do mapa numa direção real (0=Norte, 90=Leste...), já girado.
        float[] pontoDirecao(double direcaoGraus, float distanciaPx, float cx, float cy) {
            double rad = Math.toRadians(direcaoGraus - giroMapaGraus());
            return new float[]{
                    cx + (float) (Math.sin(rad) * distanciaPx),
                    cy - (float) (Math.cos(rad) * distanciaPx)};
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            quadroAgendado = false;
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float raioPx = Math.min(cx, cy) - dp(18);
            float escala = raioPx / Math.max(1, raioKm);

            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f);
            for (int i = 1; i <= 3; i++) {
                p.setColor(Color.parseColor(i == 3 ? "#2563EB" : "#1E3A5F"));
                c.drawCircle(cx, cy, raioPx * i / 3f, p);
            }
            p.setColor(Color.parseColor("#1E3A5F"));
            float[] norteLinha = pontoDirecao(0, raioPx, cx, cy);
            float[] sulLinha = pontoDirecao(180, raioPx, cx, cy);
            float[] lesteLinha = pontoDirecao(90, raioPx, cx, cy);
            float[] oesteLinha = pontoDirecao(270, raioPx, cx, cy);
            c.drawLine(norteLinha[0], norteLinha[1], sulLinha[0], sulLinha[1], p);
            c.drawLine(lesteLinha[0], lesteLinha[1], oesteLinha[0], oesteLinha[1], p);

            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.parseColor("#93C5FD")); p.setTextSize(dp(13));
            p.setTextAlign(Paint.Align.CENTER);
            // Letras acompanham a direção real, mas o texto fica sempre em pé.
            float[] posN = pontoDirecao(0, raioPx + dp(11), cx, cy);
            float[] posS = pontoDirecao(180, raioPx + dp(11), cx, cy);
            float[] posL = pontoDirecao(90, raioPx + dp(11), cx, cy);
            float[] posO = pontoDirecao(270, raioPx + dp(11), cx, cy);
            c.drawText("N", posN[0], posN[1] + dp(5), p);
            c.drawText("S", posS[0], posS[1] + dp(5), p);
            c.drawText("L", posL[0], posL[1] + dp(5), p);
            c.drawText("O", posO[0], posO[1] + dp(5), p);
            p.setTextSize(dp(11)); p.setColor(Color.parseColor("#64748B"));
            float[] posRaio = pontoDirecao(45, raioPx * 0.72f, cx, cy);
            c.drawText(raioKm + " km", posRaio[0], posRaio[1], p);

            // centro
            p.setColor(Color.parseColor("#FACC15"));
            c.drawCircle(cx, cy, dp(5), p);
            p.setColor(Color.WHITE); p.setTextSize(dp(11));
            c.drawText(temPosicao ? "você" : "sem posição", cx, cy + dp(18), p);

            for (Aviao a : avioes) {
                float[] pos = xy(a, cx, cy, escala);
                // Nunca desenha fora do círculo do raio: avião que saiu
                // do raio andando entre buscas (ou dado de raio antigo)
                // some do mapa em vez de ficar flutuando fora.
                if (Math.hypot(pos[0] - cx, pos[1] - cy) > raioPx) continue;
                boolean sel = a == selecionado;
                c.save();
                c.translate(pos[0], pos[1]);
                if (a.rumoExibido() >= 0)
                    c.rotate((float) (a.rumoExibido() - giroMapaGraus()));
                Path tri = new Path();
                float t = dp(sel ? 11 : 8);
                tri.moveTo(0, -t); tri.lineTo(t * 0.7f, t); tri.lineTo(0, t * 0.45f); tri.lineTo(-t * 0.7f, t);
                tri.close();
                p.setColor(sel ? Color.parseColor("#FACC15") : Color.parseColor("#38BDF8"));
                c.drawPath(tri, p);
                c.restore();
                p.setColor(sel ? Color.parseColor("#FEF9C3") : Color.parseColor("#BFDBFE"));
                p.setTextSize(dp(10));
                c.drawText(a.voo, pos[0], pos[1] - dp(12), p);
            }
            if (temPosicao && !pausado && !avioes.isEmpty())
                agendarQuadro(); // movimento contínuo entre uma busca e outra
            if (avioes.isEmpty()) {
                p.setColor(Color.parseColor("#94A3B8")); p.setTextSize(dp(14));
                String textoMapa;
                if (!temPosicao) textoMapa = "toque em 📍 Minha posição";
                else if (!ultimoErro.isEmpty() && ultimaBuscaBoaEm == 0)
                    // Busca falhou sem dado bom: nunca dizer que não há
                    // avião; o certo é que não conseguiu buscar.
                    textoMapa = "não consegui buscar agora, vou tentar de novo";
                else if (!ultimoErro.isEmpty())
                    textoMapa = "não consegui buscar agora, vou tentar de novo";
                else if (ultimaBuscaBoaEm == 0)
                    textoMapa = "buscando aviões…";
                else if (raioKm != raioUltimaBoa)
                    textoMapa = "ainda não consegui buscar esse raio";
                else textoMapa = "nenhum avião nesse raio agora";
                c.drawText(textoMapa, cx, cy - dp(24), p);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                float escala = (Math.min(cx, cy) - dp(18)) / Math.max(1, raioKm);
                Aviao perto = null; double melhor = dp(36);
                float raioPx = Math.min(cx, cy) - dp(18);
                for (Aviao a : avioes) {
                    float[] pos = xy(a, cx, cy, escala);
                    if (Math.hypot(pos[0] - cx, pos[1] - cy) > raioPx) continue;
                    double d = Math.hypot(pos[0] - e.getX(), pos[1] - e.getY());
                    if (d < melhor) { melhor = d; perto = a; }
                }
                if (perto != null) {
                    selecionar(perto);
                    return true;
                }
            }
            return super.onTouchEvent(e);
        }
    }
}
