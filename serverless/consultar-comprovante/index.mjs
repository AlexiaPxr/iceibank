import { S3Client, GetObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBClient } from '@aws-sdk/client-dynamodb';
import { DynamoDBDocumentClient, GetCommand } from '@aws-sdk/lib-dynamodb';

// Funcao Lambda exposta por um API Gateway: GET /comprovantes/{txId}.
// Le o indice no DynamoDB; se existir, tenta devolver o comprovante completo
// do S3 (com o indice como alternativa). Se o txId nao existir: 404.
const BUCKET = process.env.BUCKET || 'iceibank-comprovantes';
const TABELA = process.env.TABELA || 'comprovantes';
const ENDPOINT = process.env.AWS_ENDPOINT_URL; // definido no LocalStack; ausente na AWS real

const s3 = new S3Client({ forcePathStyle: Boolean(ENDPOINT) });
const dynamo = DynamoDBDocumentClient.from(new DynamoDBClient({}));

function resposta(status, corpo) {
  return {
    statusCode: status,
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
    body: JSON.stringify(corpo),
  };
}

async function lerDoS3(txId) {
  try {
    const obj = await s3.send(new GetObjectCommand({ Bucket: BUCKET, Key: `comprovantes/${txId}.json` }));
    return JSON.parse(await obj.Body.transformToString());
  } catch (erro) {
    if (erro.name === 'NoSuchKey') return null;
    throw erro;
  }
}

export async function handler(event) {
  const txId = event.pathParameters?.txId;
  // o txId vira chave de busca: aceita so o formato de um UUID (evita chaves estranhas)
  if (!txId || !/^[A-Za-z0-9-]{1,64}$/.test(txId)) {
    return resposta(400, { erro: 'txId invalido' });
  }
  try {
    const { Item } = await dynamo.send(new GetCommand({ TableName: TABELA, Key: { txId } }));
    const comprovante = (Item && (await lerDoS3(txId))) || Item || (await lerDoS3(txId));
    if (!comprovante) {
      return resposta(404, { erro: 'comprovante nao encontrado', txId });
    }
    return resposta(200, comprovante);
  } catch (erro) {
    console.error('falha ao consultar', txId, erro);
    return resposta(500, { erro: 'falha ao consultar o comprovante' });
  }
}
