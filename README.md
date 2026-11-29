# Urna Educativa — Java 21 + JavaFX + Firestore

## O que foi implementado
- Menu separado: votação, resultados públicos e administração protegida.
- Interface de votação inspirada na urna brasileira.
- Cargos: Deputado Federal (4), Deputado Estadual (5), Senador (3), Governador (2), Presidente (2).
- Dois votos para senador; não permite repetir o mesmo candidato na mesma cédula.
- Voto em branco explícito; confirmar sem número ou sem branco não é permitido.
- Cédula só é gravada em lote depois de concluir todas as etapas; cancelar descarta a cédula incompleta.
- Resultados separados por cargo e por vaga do Senado.
- Resultados filtrados pelo identificador de eleição configurável.
- Operações de Firestore fora da thread da interface.
- Senha administrativa armazenada com PBKDF2-HMAC-SHA256 e salt aleatório.

## Configurar Firebase
Coloque o JSON de credenciais de serviço em:
`config/firebase-service-account.json`

A aplicação procura esse caminho relativo ao diretório de execução. A credencial não está incluída neste ZIP.

**Segurança:** este projeto ainda usa Firebase Admin SDK diretamente no cliente desktop, portanto a chave de serviço não deve ser embutida em um instalador distribuído. Isso é aceitável apenas para testes locais controlados. Para distribuir para escolas/usuários, mova operações privilegiadas para um backend autenticado (por exemplo, Cloud Functions/Cloud Run) e nunca distribua a chave privada.

## Compilar no Windows
Requisitos: JDK 21 (incluindo jpackage) e Maven.
No PowerShell, na pasta do projeto:
```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.12.1"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
mvn clean package
```
Para gerar o app-image:
```powershell
.\build-windows.ps1
```
Saída: `dist\UrnaEducativa\UrnaEducativa.exe`.

O script não copia a chave Firebase para dentro do app-image. Para testes locais, coloque a pasta `config` ao lado do executável (em `dist\UrnaEducativa\config`) com o JSON de serviço.

## Identificador da eleição
Por padrão, os votos são gravados com `eleicaoId=simulacao-2026`. Para uma nova simulação, inicie com:
`-Durna.electionId=nome-da-eleicao`

## Estrutura esperada no Firestore
Coleção `candidatos`, documentos com:
- `nome` (string)
- `partido` (string)
- `cargo` (string)
- `numero` (string)
- `fotoUrl` (string, opcional)
- `ativo` (boolean true)

Coleção `votos`: gerada pela aplicação com campos de eleição, sessão, cargo, vaga, tipo, candidato e horário.

## Observação
Software demonstrativo/educativo, não é urna oficial nem sistema certificado pelo TSE.


## Revisão de interface e empacotamento

Esta revisão mantém a estrutura do projeto e inclui:
- bloqueio temporário do teclado e de CONFIRMA/BRANCO enquanto a lista de candidatos é carregada;
- atualização dos dados do candidato na mesma tela, sem reconstruir a janela durante a votação (evita perder cliques durante a troca de cena);
- teclado numérico maior e tela de votação com aparência mais próxima de uma urna eletrônica;
- apuração em cartões, com foto, partido, número, votos, percentual e barra de participação, incluindo candidatos sem votos;
- apuração separada para as duas vagas de senador;
- script de empacotamento com module-path explícito para os JARs JavaFX de Windows e validação do runtime.

A compilação e o empacotamento devem ser executados no Windows com JDK 21 e Maven. Esta revisão ainda precisa ser compilada e testada no computador de destino; não distribua o app-image antes de confirmar a abertura e a conexão com o Firestore.
