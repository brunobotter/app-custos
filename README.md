# Custos — servidor Go

Servidor doméstico para Windows 11. Compila com Go 1.24 e usa a biblioteca SQLite do Windows. O executável usa a porta 8085 no loopback por padrão. O banco fica em data/custos.db quando iniciado a partir da raiz do projeto.

## Compilar e executar

```powershell
go test ./...
go build -o custos.exe .
.\custos.exe
```

Verifique o servidor em outro PowerShell. O cadastro é livre para quem alcançar a API. Mantenha o servidor na rede privada, pois novos participantes podem consultar e alterar os dados compartilhados e baixar backups.

```powershell
Invoke-RestMethod http://127.0.0.1:8085/health
```

Para expor aos dois celulares por rede privada, instale e conecte os aparelhos e o Windows ao Tailscale. Configure o Tailscale Serve para encaminhar a porta local 8085 por HTTPS e use o endereço HTTPS impresso pelo serviço como URL do servidor. O processo Go deve continuar em loopback.

## Contrato para o Android

| Método | Caminho | Comportamento |
| --- | --- | --- |
| GET | /health | Retorna o estado do processo. |
| POST | /v1/join | Recebe name. O code é opcional para compatibilidade. Retorna member_id e token. Guarde o token no armazenamento protegido do aparelho. |
| GET | /v1/sync | Retorna generation, revision, member_id, members e records. As duas últimas coleções são objetos indexados por ID. Envie generation e revision como parâmetros para obter 204 quando a cópia local estiver atualizada. |
| POST | /v1/sync | Envia operation_id e records. A lista inteira é aplicada numa transação. O resultado contém revision. |
| GET | /v1/summary?month=2026-11 | Total pago no mês, pendências no fechamento, quantidade sem valor, totais por categoria e por pagador. |
| GET | /v1/export.csv | Extrato completo separado por ponto e vírgula. |

Use Authorization: Bearer TOKEN, exceto em /health e /v1/join. Campos de data seguem AAAA-MM-DD. Valores são inteiros em centavos. Cada operação e registro deve receber um UUID gerado no Android.

```json
{
  "operation_id": "7c8b85c8-2071-49db-ae80-0735cf76dc8d",
  "records": [{
    "id": "98d0e5b2-e297-4567-9a1b-0d06e1376f51",
    "version": 0,
    "kind": "expense",
    "name": "Lanche",
    "category": "ID_DA_CATEGORIA",
    "amount_cents": 3890,
    "paid_on": "2026-11-27",
    "paid_by": "ID_DO_PARTICIPANTE",
    "method": "pix"
  }]
}
```

Envie a versão zero na criação e a versão recebida na última leitura para editar. A edição envia o registro completo. Para excluir, envie id, kind, version e deleted igual a true. Preserve exclusões na cópia sincronizada. Guarde alterações ainda não enviadas em uma fila separada. Um reenvio usa o mesmo operation_id e corpo. Em caso de 409, busque a versão atual e deixe a pessoa resolver o conflito antes de usar um novo operation_id.

| Tipo | Regras |
| --- | --- |
| category | Requer name. A primeira inicialização cria categorias padrão. |
| expense | Requer category, amount_cents e pelo menos due_on ou paid_on. Em crédito, use card e due_on. Registros da mesma fatura podem ser pagos pelo mesmo lote. |
| bill | Requer category e due_on. Um valor zero indica valor a confirmar. |
| recurring | Modelo mensal com name, category, due_on e valor opcional. Gera contas até o mês atual. As alterações no modelo afetam as próximas ocorrências ainda não geradas. |
| loan | Requer name, category, due_on, amount_cents por parcela e installments de 1 a 120. A API cria as parcelas ajustando o dia para o último dia do mês quando necessário. |
| installment | Gerada pelo empréstimo. Para dar baixa, envie paid_on e paid_by com a versão atual. |

Métodos aceitos: pix, debit, cash, credit, boleto e other. Para revogar um acesso use .\custos.exe -revoke ID_DO_PARTICIPANTE.

## Backup

```powershell
.\custos.exe -backup "backups\custos-$(Get-Date -Format yyyyMMdd-HHmmss).db"
.\custos.exe -db "backups\custos-AAAAMMDD-HHMMSS.db" -listen 127.0.0.1:8081
```

O primeiro comando gera uma cópia consistente enquanto a API está em uso. O segundo permite validar a cópia em outra porta. Para restaurar em produção, pare a API, preserve o arquivo atual com outro nome, coloque a cópia em data/custos.db e mantenha as alterações Android pendentes até a nova sincronização. Ao testar uma restauração, solicite /v1/sync sem os parâmetros de cache para receber a cópia inteira. Convites e credenciais voltam ao estado da data do backup.

O teste automatizado cobre dois participantes, convite de uso único, reenvio, conflito de versão, parcelas, totais, exportação e leitura de um backup.

`install-windows.ps1` registra a inicialização no logon do usuário e um backup diário às 21h. Rode após compilar `custos.exe` e encerrar qualquer instância manual. `backup.ps1` também pode ser executado avulso. Os backups são preservados para conferência e cópia externa.

## Docker no Windows

Encerre o servidor nativo antes de subir o Compose. A API no contêiner usa o mesmo arquivo `data/custos.db` e continua publicada apenas no loopback do Windows.

```powershell
docker compose up -d --build
Invoke-RestMethod http://127.0.0.1:8085/health
```

Para revogar a sessão atual de um aparelho (o recadastro continua disponível), execute `docker compose exec api custos -revoke ID_DO_PARTICIPANTE`.

Para gerar e conferir uma cópia pela versão Docker, use um nome novo:

```powershell
$stamp = Get-Date -Format yyyyMMdd-HHmmss
docker compose exec api custos -backup "/app/backups/custos-$stamp.db"
docker compose exec api custos -db "/app/backups/custos-$stamp.db" -backup "/app/backups/conferencia-$stamp.db"
```

A pasta `backups` do Windows recebe os arquivos. O agendamento de backup do modo nativo continua descrito acima.

## Android

Abra a pasta `custos` no Android Studio e execute o app. No emulador, use `http://10.0.2.2:8085` na versão debug. Nos celulares, use o endereço HTTPS fornecido pelo Tailscale Serve. O app abre no painel local. Para compartilhar os registros, abra Configurações → Conectar ao servidor. Atualize o servidor antes do app. A primeira sincronização baixa os participantes e as categorias. Uma sessão debug do emulador que usava a porta 8080 passa automaticamente à porta 8085 ao atualizar o app.

Para testar a fila, cadastre um gasto após a primeira sincronização, com o aparelho em modo avião. Desative o modo avião, espere o contador de pendências zerar e toque em **Sincronizar** no outro aparelho. Nos conflitos de versão, o aplicativo apresenta as versões envolvidas e permite escolher qual alteração manter.

Em empréstimos, `principal_cents` registra opcionalmente o valor recebido. Os totais continuam calculados pelas parcelas. Uma despesa excluída pode ser recuperada com a versão atual do registro excluído.

## Desafios

Cada desafio é um registro `challenge` no mesmo estado SQLite, com início, fim inclusivo, filtro de dias úteis e plano em centavos na ordem dos dias elegíveis. Cada quadradinho usa um registro `reserve` identificado pelo ID do desafio e a data prevista. Desmarcar limpa a data de pagamento. A meta mensal usa a data prevista e o resumo financeiro usa a data efetiva (`reserved_cents`). Reservas não entram no CSV de gastos. O disponível usa o limite mensal definido no aparelho. Lembretes são locais, sujeitos ao agendamento do Android, no horário de Brasília.
